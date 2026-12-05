package com.z2846852.mydev

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import java.util.concurrent.Executor

/** Read-only catalog with a device-local list of assets to use. No host writes or dispatch. */
internal class KitAssetsView(
    private val activity:Activity,private val repository:KitAssetRepository,
    private val prefs:SharedPreferences,private val selectionKey:String,
    private val executor:Executor,private val open:(String)->Unit
):LinearLayout(activity) {
    private val c=DevColors
    private val catalogStatus=label("",12f)
    private val resultStatus=label("",12f)
    private val pager=label("",12f)
    private var initialized=false
    private var busy=false
    private var catalog:KitAssetCatalog?=null
    private var error=""
    private var kind:KitAssetKind?=null
    private var query=""
    private var selectedOnly=false
    private var bySize=false
    private var index=0
    private var rendered:List<KitAsset> = emptyList()
    private var batchBusy=false
    private val cached=object:LruCache<String,String>(6_000_000){
        override fun sizeOf(key:String,value:String)=value.length
    }
    private val picks=prefs.getStringSet(selectionKey,emptySet()).orEmpty().toMutableSet()
    private val grid=browser{slot->rendered.getOrNull(slot)?.let(::detail)}
    private val refresh=button("刷新清单"){load(true)}
    private val pickFilter=button("选用清单"){selectedOnly=!selectedOnly;index=0;render()}
    private val thumbAction=button("加载本页缩略图"){loadPage()}
    private val prev=button("上一页"){index--;render()}
    private val next=button("下一页"){index++;render()}
    private val pageSize=9

    init {
        orientation=VERTICAL
        catalogStatus.setPadding(dp(5),0,0,dp(3))
        val caption=label("资产库",19f)
        line().apply{addView(caption,LayoutParams(0,dp(44),1f));addView(refresh)}
        addView(catalogStatus)
        val search=EditText(activity).apply {
            setSingleLine();setTextColor(c.text);setHintTextColor(c.muted)
            hint="搜名称、图标系列或路径";textSize=14f;setPadding(dp(11),dp(6),dp(11),dp(6))
            background=shape()
            addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){query=s?.toString().orEmpty();index=0;render()}
                override fun afterTextChanged(s:Editable?){}
            })
        }
        addView(search,LayoutParams(-1,dp(48)))
        val categories=listOf("全部")+KitAssetKind.values().map{it.title}
        val picker=Spinner(activity).apply{
            contentDescription="筛选资产类别"
            adapter=object:ArrayAdapter<String>(activity,android.R.layout.simple_spinner_item,categories){
                override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View =
                    super.getView(position,convertView,parent).also{(it as? TextView)?.setTextColor(c.text)}
            }.also{it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)}
            onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){kind=KitAssetKind.values().getOrNull(position-1);index=0;render()}
                override fun onNothingSelected(parent:AdapterView<*>?){}
            }
        }
        line().apply{
            addView(picker,LayoutParams(0,dp(48),1f));addView(pickFilter)
            addView(button("按大小"){v->bySize=!bySize;v.text=if(bySize)"按名称" else "按大小";index=0;render()})
        }
        line().apply{
            addView(thumbAction,LayoutParams(0,dp(48),1f))
            addView(button("复制清单"){
                if(picks.isEmpty())Toast.makeText(activity,"选用清单是空的",Toast.LENGTH_SHORT).show()
                else copy(picks.sorted().joinToString("\n"),"已复制选用清单路径")
            })
        }
        addView(resultStatus)
        addView(grid,LayoutParams(-1,dp(364)))
        line().apply{
            addView(prev);addView(pager,LayoutParams(0,dp(42),1f));pager.gravity=Gravity.CENTER
            addView(next)
        }
        addView(label("可预览图标、插画和游戏素材；字体、设计规范可打开源文件。选用清单只保存在这台设备，不会改动 MyKit 或其他应用。",11f))
        initialized=true
        load(false)
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun label(s:String,size:Float)=TextView(activity).apply{
        text=s;textSize=size;setTextColor(if(size>=18)c.text else c.muted)
        gravity=Gravity.CENTER_VERTICAL;setPadding(dp(4),dp(4),dp(4),dp(4))
    }
    private fun shape()=GradientDrawable().apply{
        setColor(c.panel);cornerRadius=dp(9).toFloat();setStroke(dp(1),c.line)
    }
    private fun line()=LinearLayout(activity).apply{
        gravity=Gravity.CENTER_VERTICAL
        this@KitAssetsView.addView(this,LayoutParams(-1,-2))
    }
    private fun button(s:String,tap:(TextView)->Unit)=TextView(activity).apply {
        text=s;textSize=13f;setTextColor(c.blue);gravity=Gravity.CENTER
        minHeight=dp(48);setPadding(dp(8),dp(4),dp(8),dp(4));setOnClickListener{tap(this)}
    }
    private fun browser(select:((Int)->Unit)?=null)=WebView(activity).apply {
        setBackgroundColor(Color.TRANSPARENT)
        settings.javaScriptEnabled=false;settings.blockNetworkLoads=true
        settings.allowFileAccess=false;settings.allowContentAccess=false
        isVerticalScrollBarEnabled=false
        webViewClient=object:WebViewClient(){
            private fun handle(uri:Uri) {
                if(uri.scheme=="mydev-asset"&&uri.host=="pick"&&uri.pathSegments.size==1)
                    uri.lastPathSegment?.toIntOrNull()?.let{select?.invoke(it)}
            }
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean{
                if(request.isForMainFrame)handle(request.url)
                return true
            }
            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view:WebView,url:String):Boolean{handle(Uri.parse(url));return true}
        }
    }
    private fun html(body:String)="""<!doctype html><html lang="zh-CN"><head>
        <meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'">
        <style>
        *{box-sizing:border-box}body{margin:0;font:13px Roboto,sans-serif;color:#eff3fc}
        .grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:6px}
        a{display:flex;flex-direction:column;text-decoration:none;color:inherit;border:1px solid #384960;border-radius:10px;
          overflow:hidden;min-width:0;background:#192336;padding:5px}
        .pic{height:70px;background:#dce6f5;color:#314159;border-radius:5px;display:grid;place-items:center;overflow:hidden}
        .pic img{width:100%;height:100%;max-height:70px;object-fit:contain;padding:5px}
        .name{display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:5px}
        .meta{font-size:10px;color:#aebcd1;margin-top:3px}
        .full{height:215px;background:#dce6f5;border-radius:9px;display:grid;place-items:center;color:#314159}
        .full img{width:100%;height:100%;max-height:215px;object-fit:contain;padding:10px}
        </style></head><body>"""+body+"</body></html>"
    private fun output(web:WebView,body:String)=web.loadDataWithBaseURL(null,html(body),"text/html","UTF-8",null)
    private fun safe(s:String)=android.text.TextUtils.htmlEncode(s)
    private fun size(n:Long)=when{
        n<0->"大小未知";n<1024->"$n B";n<1024*1024->"%.1f KB".format(java.util.Locale.ROOT,n/1024.0)
        else->"%.1f MB".format(java.util.Locale.ROOT,n/1048576.0)
    }
    private fun load(network:Boolean){
        if(busy)return
        busy=true;error="";render()
        executor.execute{
            val result=runCatching{if(network)repository.refresh() else repository.cached()}
            activity.runOnUiThread{
                if(activity.isDestroyed||!isAttachedToWindow)return@runOnUiThread
                busy=false
                result.onSuccess{if(it!=null)catalog=it}
                result.onFailure{error=it.message?:"未知错误"}
                render()
            }
        }
    }
    private fun render(){
        if(!initialized)return
        refresh.isEnabled=!busy
        refresh.text=if(busy)"读取中…" else if(catalog==null)"读取清单" else "刷新清单"
        pickFilter.text=if(selectedOnly)"显示全部" else "选用 "+picks.size
        val data=catalog
        catalogStatus.text=when{
            busy&&data==null->"正在读取资产清单…"
            data==null->error.takeIf{it.isNotEmpty()}?.let{"读取失败："+it}?: "还没有本机清单，点「读取清单」"
            else->data.assets.size.toString()+" 项 · "+data.commit.take(8)+
                (if(busy)" · 刷新中" else "")+(if(error.isEmpty())"" else " · 刷新失败，保留旧清单")
        }
        val result=data?.filter(query,kind,selectedOnly,picks,bySize).orEmpty()
        val pages=((result.size+pageSize-1)/pageSize).coerceAtLeast(1)
        index=index.coerceIn(0,pages-1)
        rendered=result.drop(index*pageSize).take(pageSize)
        val ready=rendered.count{cached[it.blob]!=null}
        resultStatus.text=if(data==null)"" else if(result.isEmpty())"没有匹配的资产" else
            "找到 "+result.size+" 项 · 本页 "+ready+"/"+rendered.count{it.supportsPreview}+" 张缩略图"+(if(batchBusy)" · 加载中" else "")
        pager.text=if(result.isEmpty())"" else "${index+1} / $pages"
        prev.isEnabled=index>0;next.isEnabled=index+1<pages
        thumbAction.isEnabled=!batchBusy&&rendered.any{it.supportsPreview&&cached[it.blob]==null}
        thumbAction.alpha=if(thumbAction.isEnabled)1f else .5f
        grid.visibility=if(rendered.isEmpty())GONE else VISIBLE
        if(rendered.isEmpty())return
        grid.layoutParams=grid.layoutParams.apply{height=dp(((rendered.size+2)/3)*128)}
        val tiles=rendered.mapIndexed{i,a->
            val img=cached[a.blob]?.let{"<img alt=\"\" src=\""+it+"\">"}?:safe(a.kind.title)
            val favorite=if(a.path in picks)"★ " else ""
            "<a href=\"mydev-asset://pick/$i\" aria-label=\""+safe(favorite+a.name)+"\"><span class=\"pic\">"+img+
                "</span><span class=\"name\">"+safe(favorite+a.name)+"</span><span class=\"meta\">"+
                safe(a.kind.title+" · "+size(a.bytes))+"</span></a>"
        }
        output(grid,"<div class=\"grid\">"+tiles.joinToString("")+"</div>")
    }
    private fun loadPage(){
        if(batchBusy)return
        val batch=rendered.filter{it.supportsPreview&&cached[it.blob]==null}
        if(batch.isEmpty())return
        batchBusy=true;render()
        executor.execute{
            val pending=batch.map{a->a.blob to runCatching{repository.preview(a)}}
            activity.runOnUiThread{
                if(activity.isDestroyed||!isAttachedToWindow)return@runOnUiThread
                pending.forEach{(sha,res)->res.onSuccess{cached.put(sha,it)}}
                batchBusy=false;render()
                val failed=pending.count{it.second.isFailure}
                if(failed>0)Toast.makeText(activity,"$failed 张缩略图未能加载，点单个素材可重试",Toast.LENGTH_SHORT).show()
            }
        }
    }
    private fun copy(value:String,message:String){
        val clipboard=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("MyKit 资产路径",value))
        Toast.makeText(activity,message,Toast.LENGTH_SHORT).show()
    }
    private fun detail(item:KitAsset){
        val snap=catalog?:return
        val body=LinearLayout(activity).apply{orientation=VERTICAL;setPadding(dp(14),dp(4),dp(14),dp(4))}
        val preview=browser()
        if(item.supportsPreview)body.addView(preview,LayoutParams(-1,dp(215)))
        body.addView(label(item.kind.title+" · "+size(item.bytes)+"\n"+item.path,12f).apply{setTextIsSelectable(true)})
        val actions=LinearLayout(activity)
        actions.addView(button("复制路径"){copy(item.path,"已复制资产路径")},LayoutParams(0,dp(48),1f))
        actions.addView(button("打开源文件"){
            val path=item.path.split('/').joinToString("/"){Uri.encode(it)}
            open("https://github.com/z2846852/mykit/blob/"+snap.commit+"/"+path)
        },LayoutParams(0,dp(48),1f))
        body.addView(actions)
        val dialog=AlertDialog.Builder(activity).setTitle(item.name).setView(body)
            .setPositiveButton(if(item.path in picks)"移出选用" else "加入选用"){_,_->
                if(!picks.add(item.path))picks.remove(item.path)
                prefs.edit().putStringSet(selectionKey,picks.toSet()).apply();render()
            }.setNegativeButton("关闭",null).create()
        dialog.setOnDismissListener{if(preview.parent!=null)body.removeView(preview);preview.destroy()}
        dialog.show()
        if(!item.supportsPreview)return
        fun image(data:String)=output(preview,"<div class=\"full\"><img alt=\"\" src=\""+data+"\"></div>")
        val hit=cached[item.blob]
        if(hit!=null){image(hit);return}
        output(preview,"<div class=\"full\">正在读取预览…</div>")
        executor.execute{
            val data=runCatching{repository.preview(item)}
            activity.runOnUiThread{
                if(activity.isDestroyed||!dialog.isShowing)return@runOnUiThread
                data.onSuccess{cached.put(item.blob,it);image(it)}.onFailure{
                    output(preview,"<div class=\"full\">预览失败，可以打开源文件</div>")
                }
            }
        }
    }
    override fun onDetachedFromWindow(){
        super.onDetachedFromWindow()
        // Each pane owns its WebView; old renders and pending requests are ignored after navigation.
        android.os.Handler(activity.mainLooper).post{
            if(!isAttachedToWindow){if(grid.parent==this)removeView(grid);grid.destroy()}
        }
    }
}
