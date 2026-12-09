package com.z2846852.mydev

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.text.TextUtils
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
    private var packPath:String?=null
    private var rootIndex=0
    private var autoBatchKey=""
    private val packBack=button("‹ 全部资源包"){packPath=null;index=rootIndex;render()}
    private val packPageSize=4
    private var rendered:List<KitAsset> = emptyList()
    private var batchBusy=false
    private val cached=object:LruCache<String,Bitmap>(12*1024*1024){
        override fun sizeOf(key:String,value:Bitmap)=value.byteCount
    }
    private val failures=mutableSetOf<String>()
    private val picks=prefs.getStringSet(selectionKey,emptySet()).orEmpty().toMutableSet()
    private val grid=LinearLayout(activity).apply{orientation=VERTICAL}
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
        addView(packBack)
        addView(resultStatus)
        addView(grid,LayoutParams(-1,-2))
        line().apply{
            addView(prev);addView(pager,LayoutParams(0,dp(42),1f));pager.gravity=Gravity.CENTER
            addView(next)
        }
        addView(label("可预览图标、插画和游戏素材；字体、设计规范可打开源文件。选用清单只保存在这台设备，不会改动 MyKit 或其他应用。",11f))
        initialized=true
        post{load(false)}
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
    private fun picture(height:Int):FrameLayout=FrameLayout(activity).apply{
        background=GradientDrawable().apply{setColor(Color.rgb(220,230,245));cornerRadius=dp(5).toFloat()}
        layoutParams=LayoutParams(-1,dp(height))
    }
    private fun showPicture(frame:FrameLayout,bitmap:Bitmap?,message:String){
        frame.removeAllViews()
        if(bitmap!=null){
            frame.addView(ImageView(activity).apply{
                scaleType=ImageView.ScaleType.FIT_CENTER
                setPadding(dp(5),dp(5),dp(5),dp(5))
                setImageBitmap(bitmap)
            },FrameLayout.LayoutParams(-1,-1))
        }else{
            frame.addView(TextView(activity).apply{
                text=message;textSize=12f;gravity=Gravity.CENTER;setTextColor(Color.rgb(49,65,89))
            },FrameLayout.LayoutParams(-1,-1))
        }
    }
    private fun size(n:Long)=when{
        n<0->"大小未知";n<1024->"$n B";n<1024*1024->"%.1f KB".format(java.util.Locale.ROOT,n/1024.0)
        else->"%.1f MB".format(java.util.Locale.ROOT,n/1048576.0)
    }
    private fun load(network:Boolean){
        if(busy)return
        busy=true;error="";render()
        executor.execute{
            val result=runCatching{if(network)repository.refresh() else repository.cached()?:repository.refresh()}
            activity.runOnUiThread{
                if(activity.isDestroyed||!isAttachedToWindow)return@runOnUiThread
                busy=false
                result.onSuccess{if(it!=null){catalog=it;if(packPath!=null&&it.packs(it.assets).none{p->p.path==packPath})packPath=null}}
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
        val all=data?.filter(query,kind,selectedOnly,picks,bySize).orEmpty()
        packBack.visibility=if(packPath==null)GONE else VISIBLE
        if(packPath==null){renderPacks(data,all);return}
        thumbAction.text="加载本页缩略图"
        val result=data?.packs(all)?.firstOrNull{it.path==packPath}?.assets.orEmpty()
        val pages=((result.size+pageSize-1)/pageSize).coerceAtLeast(1)
        index=index.coerceIn(0,pages-1)
        rendered=result.drop(index*pageSize).take(pageSize)
        val ready=rendered.count{cached[it.blob]!=null}
        resultStatus.text=if(data==null)"" else if(result.isEmpty())"没有匹配的资产" else
            (packPath?.substringAfterLast('/')?:"")+" · "+result.size+" 项 · 本页 "+ready+"/"+rendered.count{it.supportsPreview}+" 张缩略图"+(if(batchBusy)" · 加载中" else "")
        pager.text=if(result.isEmpty())"" else "${index+1} / $pages"
        prev.isEnabled=index>0;next.isEnabled=index+1<pages
        thumbAction.isEnabled=!batchBusy&&rendered.any{it.supportsPreview&&cached[it.blob]==null}
        thumbAction.alpha=if(thumbAction.isEnabled)1f else .5f
        grid.visibility=if(rendered.isEmpty())GONE else VISIBLE
        if(rendered.isEmpty())return
        grid.removeAllViews()
        rendered.chunked(3).forEach{items->
            val row=LinearLayout(activity).apply{orientation=HORIZONTAL}
            items.forEach{a->
                val tile=LinearLayout(activity).apply{
                    orientation=VERTICAL;background=shape();setPadding(dp(5),dp(5),dp(5),dp(5))
                    isClickable=true;isFocusable=true;contentDescription=a.name
                    setOnClickListener{detail(a)}
                }
                val pic=picture(70)
                val bitmap=cached[a.blob]
                val placeholder=when{
                    !a.supportsPreview->a.kind.title
                    a.blob in failures->"预览失败 · 点击重试"
                    else->"未加载"
                }
                showPicture(pic,bitmap,placeholder)
                tile.addView(pic)
                val favorite=if(a.path in picks)"★ " else ""
                tile.addView(TextView(activity).apply{
                    text=favorite+a.name;textSize=13f;setTextColor(c.text)
                    maxLines=1;ellipsize=TextUtils.TruncateAt.END
                },LayoutParams(-1,dp(22)))
                tile.addView(TextView(activity).apply{
                    text=a.kind.title+" · "+size(a.bytes);textSize=10f;setTextColor(c.muted)
                    maxLines=1;ellipsize=TextUtils.TruncateAt.END
                },LayoutParams(-1,dp(18)))
                row.addView(tile,LayoutParams(0,dp(128),1f).apply{setMargins(dp(3),dp(3),dp(3),dp(3))})
            }
            repeat(3-items.size){row.addView(Space(activity),LayoutParams(0,dp(128),1f).apply{setMargins(dp(3),dp(3),dp(3),dp(3))})}
            grid.addView(row,LayoutParams(-1,-2))
        }
    }
    private fun renderPacks(data:KitAssetCatalog?,items:List<KitAsset>){
        val packs=data?.packs(items).orEmpty()
        val pages=((packs.size+packPageSize-1)/packPageSize).coerceAtLeast(1)
        index=index.coerceIn(0,pages-1)
        val page=packs.drop(index*packPageSize).take(packPageSize)
        rendered=page.flatMap{it.representative}.distinctBy{it.blob}
        resultStatus.text=if(data==null)"" else "共 "+packs.size+" 个资源包 · "+items.size+" 项"+(if(batchBusy)" · 正在加载代表图" else "")
        pager.text=if(packs.isEmpty())"" else "${index+1} / $pages"
        prev.isEnabled=index>0;next.isEnabled=index+1<pages
        thumbAction.text="重试本页代表图"
        thumbAction.isEnabled=!batchBusy&&rendered.any{cached[it.blob]==null}
        thumbAction.alpha=if(thumbAction.isEnabled)1f else .5f
        grid.removeAllViews();grid.visibility=if(page.isEmpty())GONE else VISIBLE
        for(pack in page){
            val tile=LinearLayout(activity).apply{
                orientation=VERTICAL;background=shape();setPadding(dp(8),dp(5),dp(8),dp(7))
                isClickable=true;isFocusable=true;contentDescription=pack.title+"，"+pack.assets.size+" 项"
                setOnClickListener{rootIndex=index;packPath=pack.path;index=0;render()}
            }
            tile.addView(label("▸ "+pack.title+" · "+pack.assets.size+" 项",18f))
            tile.addView(label(pack.path,11f))
            val samples=LinearLayout(activity).apply{orientation=HORIZONTAL}
            for(a in pack.representative){
                val pic=picture(58)
                showPicture(pic,cached[a.blob],if(a.blob in failures)"预览失败" else "▧")
                samples.addView(pic,LayoutParams(0,dp(58),1f).apply{setMargins(dp(3),0,dp(3),0)})
            }
            if(samples.childCount>0)tile.addView(samples,LayoutParams(-1,-2))
            grid.addView(tile,LayoutParams(-1,-2).apply{setMargins(dp(3),dp(4),dp(3),dp(4))})
        }
        val key=rendered.joinToString(","){it.blob}
        // Automatically fetch only the visible folders' representative images, never the whole tree.
        if(!batchBusy&&key.isNotBlank()&&key!=autoBatchKey&&thumbAction.isEnabled){
            autoBatchKey=key
            post{if(isAttachedToWindow&&packPath==null&&key==rendered.joinToString(","){it.blob})loadPage()}
        }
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
                pending.forEach{(sha,res)->res.onSuccess{cached.put(sha,it);failures.remove(sha)}.onFailure{failures.add(sha)}}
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
        val preview=picture(215)
        if(item.supportsPreview)body.addView(preview)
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
        dialog.show()
        if(!item.supportsPreview)return
        val hit=cached[item.blob]
        if(hit!=null){showPicture(preview,hit,"");return}
        showPicture(preview,null,"正在读取预览…")
        executor.execute{
            val data=runCatching{repository.preview(item)}
            activity.runOnUiThread{
                if(activity.isDestroyed||!dialog.isShowing)return@runOnUiThread
                data.onSuccess{
                    cached.put(item.blob,it);failures.remove(item.blob)
                    showPicture(preview,it,"");render()
                }.onFailure{
                    failures.add(item.blob)
                    showPicture(preview,null,"预览失败："+(it.message?:"无法解码")+"；可打开源文件")
                    render()
                }
            }
        }
    }
}
