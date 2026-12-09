package com.z2846852.mydev

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import com.z2846852.mykit.GitHubClient
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.Executor

internal object KitReviewFormat {
    const val SUGGESTIONS="data/mydev/kit/suggestions.json"
    const val REVIEWS="data/mydev/kit/reviews.json"
    data class Idea(val id:String,val revision:Int,val title:String,val summary:String,val test:String,val evidence:String,
        val targets:String="",val plan:String=""){
        val key get()="$id@$revision"
    }
    fun ideas(text:String):List<Idea>{
        val obj=JSONObject(text)
        require(obj.getInt("schema_version")==1){"不支持的建议格式"}
        val rows=obj.getJSONArray("items")
        require(rows.length()<=100){"建议过多"}
        val out=(0 until rows.length()).map{i->
            val r=rows.getJSONObject(i)
            val id=r.getString("id");val revision=r.getInt("revision")
            require(id.matches(Regex("[a-z0-9-]{1,64}"))&&revision>0){"建议编号无效"}
            val evidence=r.getString("evidence")
            require(evidence.startsWith("https://github.com/z2846852/")){"建议证据链接无效"}
            Idea(id,revision,r.getString("title").take(100),r.getString("summary").take(900),r.getString("test").take(550),evidence,r.optString("targets").take(420),r.optString("plan").take(1800))
        }
        require(out.distinctBy{it.id}.size==out.size){"建议编号重复"}
        return out
    }
    fun apply(review:JSONObject,current:List<Idea>,draft:Map<String,Boolean>,stamp:String):JSONObject{
        require(review.getInt("schema_version")==1){"不支持的审核格式"}
        val out=JSONObject(review.toString());val decisions=out.getJSONObject("decisions")
        require(draft.keys.all{key->current.any{it.key==key}}){"建议版本已变化，未上传；请清除旧草稿后重新勾选"}
        for((key,value) in draft)decisions.put(key,JSONObject().put("selected",value).put("updated_at",stamp))
        return out
    }
}

internal class KitReviewStore(context:Context,private val token:String){
    private val client=GitHubClient(context,FeedbackInbox.DIARY_REPO)
    data class File(val sha:String,val text:String)
    data class Loaded(val branch:String,val catalog:File,val ideas:List<KitReviewFormat.Idea>,val reviews:File,val saved:JSONObject)
    private fun enc(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun branch():String{
        require(token.isNotBlank()){"请先配置可读写私有 My Diary 的 PAT"}
        return FeedbackInbox.privateDiaryBranch(client.repositoryInfo(token))
    }
    private fun read(path:String,branch:String,optional:Boolean=false):File{
        val obj=try{client.getJson("/contents/$path?ref="+enc(branch),token,1_000_000)}
            catch(e:GitHubClient.HttpError){
                if(optional&&e.status==404){
                    client.getJson("/git/ref/heads/"+enc(branch),token,64_000)
                    return File("","{\"schema_version\":1,\"decisions\":{}}")
                }
                throw e
            }
        require(obj.optString("type")=="file"&&obj.optString("encoding")=="base64"&&!obj.has("target")){"文件格式不支持"}
        val sha=obj.getString("sha");require(sha.matches(Regex("[a-f0-9]{40}")))
        return File(sha,String(Base64.decode(obj.getString("content"),Base64.DEFAULT),Charsets.UTF_8))
    }
    fun load():Loaded{
        val branch=branch()
        val catalog=read(KitReviewFormat.SUGGESTIONS,branch)
        val reviews=read(KitReviewFormat.REVIEWS,branch,true)
        val saved=JSONObject(reviews.text)
        require(saved.getInt("schema_version")==1){"不支持的审核格式"}
        return Loaded(branch,catalog,KitReviewFormat.ideas(catalog.text),reviews,saved.getJSONObject("decisions"))
    }
    fun save(expected:Loaded,draft:Map<String,Boolean>,phase:(Int)->Unit={}):Loaded{
        val current=load()
        phase(2)
        require(current.branch==expected.branch&&current.catalog.sha==expected.catalog.sha){"建议已变更，请刷新后重新核对"}
        for((key,wanted) in draft){
            fun value(obj:JSONObject)=obj.optJSONObject(key)?.optBoolean("selected")
            val actual=value(current.saved)
            require(actual==value(expected.saved)||actual==wanted){"另一设备改了同一条建议。刷新后再确认，勾选保留。"}
        }
        val next=KitReviewFormat.apply(JSONObject(current.reviews.text),current.ideas,draft,Instant.now().toString())
        val payload=JSONObject().put("message","data: review Kit reuse suggestions").put("branch",current.branch)
            .put("content",Base64.encodeToString(next.toString(2).toByteArray(Charsets.UTF_8),Base64.NO_WRAP))
        if(current.reviews.sha.isNotBlank())payload.put("sha",current.reviews.sha)
        phase(3)
        val conn=(URL("https://api.github.com/repos/"+FeedbackInbox.DIARY_REPO+"/contents/"+KitReviewFormat.REVIEWS).openConnection() as HttpURLConnection).apply{
            requestMethod="PUT";instanceFollowRedirects=false;connectTimeout=15000;readTimeout=30000;doOutput=true
            setRequestProperty("User-Agent","My Plan")
            setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("Authorization","Bearer $token")
            setRequestProperty("Content-Type","application/json; charset=utf-8")
        }
        try{
            val bytes=payload.toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size);conn.outputStream.use{it.write(bytes)}
            require(conn.responseCode in listOf(200,201)){"审核上传失败 HTTP "+conn.responseCode+"；勾选已保留"}
        }finally{conn.disconnect()}
        phase(4)
        val committed=load()
        check(draft.all{(k,v)->committed.saved.optJSONObject(k)?.optBoolean("selected")==v}){"审核结果还未能确认，草稿保留"}
        return committed
    }
}

internal class KitReviewPanel(context:Context,token:String,private val prefs:SharedPreferences,
    private val scope:String,private val executor:Executor,private val ui:((()->Unit)->Unit),private val open:(String)->Unit,
    private val beginUpload:()->Boolean,private val reportUpload:(Int)->Unit,private val endUpload:()->Unit)
    :LinearLayout(context){
    private val store=KitReviewStore(context.applicationContext,token)
    private val status=TextView(context)
    private val uploadBar=android.widget.ProgressBar(context,null,android.R.attr.progressBarStyleHorizontal).apply{max=4;visibility=GONE}
    private val rows=LinearLayout(context).apply{orientation=VERTICAL}
    private val refresh=Button(context).apply{text="刷新建议"}
    private val save=Button(context).apply{text="上传审核"}
    private val reset=Button(context).apply{text="清除未上传草稿"}
    private val draft=linkedMapOf<String,Boolean>()
    private var loaded:KitReviewStore.Loaded?=null
    private var busy=false
    private var started=false
    init{
        orientation=VERTICAL
        val previous=runCatching{JSONObject(prefs.getString(scope,"{}")?:"{}")}.getOrDefault(JSONObject())
        for(key in previous.keys())draft[key]=previous.optBoolean(key)
        addView(TextView(context).apply{text="勾选表示值得抽象复用。上传只保存审核结果，不合并代码、不分发。";textSize=14f})
        addView(status);addView(uploadBar);addView(rows)
        addView(refresh);addView(save);addView(reset)
        refresh.setOnClickListener{fetch(false)}
        save.setOnClickListener{fetch(true)}
        reset.setOnClickListener{draft.clear();persist();render("未上传草稿已清除")}
        render("等待读取建议…")
    }
    override fun onAttachedToWindow(){super.onAttachedToWindow();if(!started){started=true;fetch(false)}}
    private fun persist(){
        val obj=JSONObject();draft.forEach{(k,v)->obj.put(k,v)}
        prefs.edit().putString(scope,obj.toString()).apply()
    }
    private fun render(note:String){
        status.text=note+(if(draft.isEmpty())"" else " · "+draft.size+" 项未上传")
        refresh.isEnabled=!busy;save.isEnabled=!busy&&draft.isNotEmpty()&&loaded!=null
        reset.isEnabled=!busy&&draft.isNotEmpty()
        rows.removeAllViews()
        val document=loaded?:return
        if(document.ideas.isEmpty())rows.addView(TextView(context).apply{text="暂无候选建议"})
        for(idea in document.ideas){
            val check=CheckBox(context).apply{text=idea.title;isEnabled=!busy
                isChecked=draft[idea.key]?:document.saved.optJSONObject(idea.key)?.optBoolean("selected")?:false}
            val recorded=document.saved.optJSONObject(idea.key)
            val heading=TextView(context).apply{
                val decision=when{
                    draft[idea.key]==true->"已勾选 · 待上传"
                    draft[idea.key]==false->"取消勾选 · 待上传"
                    recorded?.optBoolean("selected")==true->"已上传 · 同意复用"
                    recorded!=null->"已上传 · 取消勾选"
                    else->"未审核"
                }
                val at=recorded?.optString("updated_at").orEmpty()
                text=buildString{
                    append("v").append(idea.revision).append(" · ").append(decision)
                    if(at.isNotBlank())append("\n上次确认：").append(at)
                    append("\n\n为什么值得复用\n").append(idea.summary)
                    append("\n\n适用应用\n").append(idea.targets.ifBlank{"尚未注明"})
                    append("\n\n怎么改\n").append(idea.plan.ifBlank{"尚未补充具体方案"})
                    append("\n\n怎么验\n").append(idea.test)
                }
                setPadding(12,0,12,12)
            }
            check.setOnCheckedChangeListener{_,yes->
                val existing=document.saved.optJSONObject(idea.key)?.optBoolean("selected")?:false
                if(yes==existing)draft.remove(idea.key) else draft[idea.key]=yes
                persist();render(if(draft.isEmpty())"没有待上传改动" else "勾选已保存在本机")
            }
            rows.addView(check);rows.addView(heading)
            rows.addView(Button(context).apply{text="查看原实现";setOnClickListener{open(idea.evidence)}})
        }
    }
    private fun fetch(writing:Boolean){
        if(busy)return
        val baseline=loaded
        val offered=draft.toMap()
        if(writing&&(baseline==null||offered.isEmpty()||!beginUpload()))return
        if(writing){uploadBar.visibility=VISIBLE;uploadBar.progress=1}
        busy=true;render(if(writing)"正在上传审核…" else "正在读取私有建议…")
        executor.execute{
            val out=runCatching{if(writing)store.save(checkNotNull(baseline),offered){step->
                reportUpload(step)
                ui{if(isAttachedToWindow){uploadBar.progress=step;status.text=PlanUploadStage.message(step)}}
            } else store.load()}
            ui{
                if(writing){endUpload();uploadBar.visibility=GONE}
                busy=false
                out.fold({ data->
                    loaded=data
                    if(writing){offered.forEach{(k,v)->if(draft[k]==v)draft.remove(k)};persist()}
                    if(isAttachedToWindow){
                        val verified=data.ideas.count{idea->data.saved.has(idea.key)}
                        val note=if(writing)"已从 GitHub 核对 "+offered.size+" 项 · 不触发合并"
                            else "共 "+data.ideas.size+" 条建议 · 已上传审核 "+verified+" 项"
                        render(note)
                    }
                },{e->if(isAttachedToWindow)render((e.message?:"读取失败").take(140))})
            }
        }
    }
}
