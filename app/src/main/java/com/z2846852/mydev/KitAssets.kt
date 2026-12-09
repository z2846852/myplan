package com.z2846852.mydev

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import com.caverock.androidsvg.SVG
import android.util.AtomicFile
import android.util.Base64
import com.z2846852.mykit.GitHubClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

internal enum class KitAssetKind(val title:String) {
    ICON("图标"), ILLUSTRATION("插画"), GAME("游戏素材"), FONT("字体"), DESIGN("设计规范")
}
internal data class KitAsset(val path:String,val blob:String,val bytes:Long,val kind:KitAssetKind) {
    val name get()=path.substringAfterLast('/')
    val mime get()=when(name.substringAfterLast('.').lowercase(Locale.ROOT)){
        "svg"->"image/svg+xml";"png"->"image/png";"jpg","jpeg"->"image/jpeg";"webp"->"image/webp";"gif"->"image/gif";else->null
    }
    val supportsPreview get()=mime!=null&&bytes in 1L..(if(mime=="image/svg+xml")75_000L else MAX_PREVIEW.toLong())
    companion object { const val MAX_PREVIEW=1_500_000 }
}
internal data class KitAssetPack(val path:String,val assets:List<KitAsset>){
    val title get()=path.substringAfterLast('/')
    val representative get()=assets.filter{it.supportsPreview}
        .sortedWith(compareBy<KitAsset>{it.mime!="image/svg+xml"}.thenBy{it.name}.thenBy{it.path})
        .distinctBy{it.blob}.take(3)
}
internal data class KitAssetCatalog(val commit:String,val assets:List<KitAsset>){
    fun filter(query:String,kind:KitAssetKind?,onlySelected:Boolean,selection:Set<String>,sortBySize:Boolean):List<KitAsset>{
        val words=query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter{it.isNotEmpty()}
        val result=assets.filter{a->
            (kind==null||kind==a.kind)&&(!onlySelected||a.path in selection)&&
                words.all{it in a.path.lowercase(Locale.ROOT)}
        }
        return if(sortBySize)result.sortedWith(compareByDescending<KitAsset>{it.bytes}.thenBy{it.path}) else result
    }
    fun packs(items:List<KitAsset>):List<KitAssetPack> = items.groupBy(::packPath)
        .map{(path,assets)->KitAssetPack(path,assets)}
        .sortedBy{it.path}

    private fun packPath(asset:KitAsset):String{
        val parts=asset.path.split('/')
        return when{
            parts.getOrNull(1)=="packs"&&parts.size>=4->parts.take(3).joinToString("/")
            parts.getOrNull(1)=="launcher-icons"&&parts.size>=4->parts.take(3).joinToString("/")
            else->parts.take(2).joinToString("/")
        }
    }
    companion object {
        private val sha=Regex("[a-f0-9]{40}")
        fun parse(commit:String,tree:JSONObject):KitAssetCatalog {
            require(sha.matches(commit)&&!tree.optBoolean("truncated")){"资产清单不完整"}
            val rows=tree.getJSONArray("tree")
            val items=(0 until rows.length()).mapNotNull{i->
                val row=rows.optJSONObject(i)?:return@mapNotNull null
                if(row.optString("type")!="blob")return@mapNotNull null
                val path=row.optString("path")
                val hash=row.optString("sha")
                if(!sha.matches(hash)||path.split('/').any{it.isBlank()||it=="."||it==".."})return@mapNotNull null
                val ext=path.substringAfterLast('.').lowercase(Locale.ROOT)
                val isImage=ext in setOf("svg","png","jpg","jpeg","webp","gif")
                val kind=when {
                    path.startsWith("game-assets/packs/")&&isImage->KitAssetKind.GAME
                    path.startsWith("ui-assets/launcher-icons/")&&isImage->KitAssetKind.ICON
                    !path.startsWith("ui-assets/")->null
                    isImage&&"/icons/" in path->KitAssetKind.ICON
                    isImage&&"/illustrations/" in path->KitAssetKind.ILLUSTRATION
                    ext in setOf("ttf","otf","woff","woff2")&&"/fonts/" in path->KitAssetKind.FONT
                    path.startsWith("ui-assets/design/")&&ext in setOf("md","json")->KitAssetKind.DESIGN
                    else->null
                } ?: return@mapNotNull null
                KitAsset(path,hash,row.optLong("size",-1),kind)
            }.distinctBy{it.path}.sortedWith(compareBy<KitAsset>{it.kind.ordinal}.thenBy{it.name}.thenBy{it.path})
            return KitAssetCatalog(commit,items)
        }
    }
}
internal class KitAssetRepository(context:Context,private val account:String,private val token:String) {
    private val client=GitHubClient(context,"z2846852/mykit")
    private val cache=AtomicFile(File(context.cacheDir,"kit-assets-"+account.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_-]"),"_")+".json"))
    fun cached():KitAssetCatalog?=runCatching{
        val saved=JSONObject(cache.readFully().toString(Charsets.UTF_8))
        KitAssetCatalog.parse(saved.getString("commit"),saved.getJSONObject("data"))
    }.getOrNull()
    fun refresh():KitAssetCatalog {
        val sha=client.getJson("/git/ref/heads/main",token).getJSONObject("object").getString("sha")
        require(sha.matches(Regex("[a-f0-9]{40}")))
        val candidate=client.getJson("/git/trees/"+sha+"?recursive=1",token,4_000_000)
        val catalog=KitAssetCatalog.parse(sha,candidate)
        // Save only allowed asset paths, not the complete file tree.
        val rows=JSONArray()
        catalog.assets.forEach{a->rows.put(JSONObject().put("path",a.path).put("sha",a.blob).put("type","blob").put("size",a.bytes))}
        val data=JSONObject().put("commit",sha).put("data",JSONObject().put("tree",rows)).toString().toByteArray(Charsets.UTF_8)
        runCatching {
            val out=cache.startWrite()
            try{out.write(data);cache.finishWrite(out)}catch(e:Exception){cache.failWrite(out);throw e}
        }
        return catalog
    }
    fun preview(item:KitAsset):Bitmap {
        require(item.supportsPreview){"此文件不支持内嵌预览"}
        val raw=client.getJson("/git/blobs/"+item.blob,token,2_200_000)
        require(raw.optString("encoding")=="base64"){"预览格式不支持"}
        val bytes=Base64.decode(raw.getString("content"),Base64.DEFAULT)
        require(bytes.size.toLong()==item.bytes&&KitCompare.blobSha(bytes)==item.blob){"预览文件校验失败"}
        if(item.mime=="image/svg+xml")return SvgAssetPreview.render(bytes)
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        val dimension=maxOf(bounds.outWidth,bounds.outHeight)
        require(bounds.outWidth>0&&bounds.outHeight>0&&dimension<=16_384){"图片尺寸不适合预览"}
        var sample=1
        while(dimension/sample>800)sample*=2
        val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{inSampleSize=sample})
            ?:error("无法解码图片")
        val pixels=maxOf(bitmap.width,bitmap.height)
        val preview=if(pixels<=440)bitmap else Bitmap.createScaledBitmap(bitmap,
            (bitmap.width*440/pixels).coerceAtLeast(1),(bitmap.height*440/pixels).coerceAtLeast(1),true)
        if(preview!==bitmap)bitmap.recycle()
        return preview
    }
}

/** Native, bounded, local-only SVG preview. Original bytes remain unchanged. */
internal object SvgAssetPreview {
    fun checkedText(bytes:ByteArray):String {
        require(bytes.size in 1..75_000){"SVG 文件大小不适合预览"}
        val text=bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        require(!Regex("<!\\s*(DOCTYPE|ENTITY)",RegexOption.IGNORE_CASE).containsMatchIn(text)){
            "SVG 不允许包含外部实体或文档类型声明"
        }
        return text
    }
    fun render(bytes:ByteArray):Bitmap {
        val svg=SVG.getFromString(checkedText(bytes))
        if(svg.documentViewBox==null){
            val w=svg.documentWidth
            val h=svg.documentHeight
            require(w.isFinite()&&h.isFinite()&&w>0f&&h>0f){"SVG 缺少有效尺寸"}
            svg.setDocumentViewBox(0f,0f,w,h)
        }
        svg.setDocumentWidth(440f)
        svg.setDocumentHeight(440f)
        val bitmap=Bitmap.createBitmap(440,440,Bitmap.Config.ARGB_8888)
        try{
            svg.renderToCanvas(Canvas(bitmap))
            return bitmap
        }catch(e:Exception){
            bitmap.recycle()
            throw e
        }
    }
}
