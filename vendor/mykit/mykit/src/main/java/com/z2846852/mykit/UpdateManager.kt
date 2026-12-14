package com.z2846852.mykit

import android.app.AlertDialog
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.pm.PackageInstaller
import android.app.PendingIntent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.text.format.Formatter
import android.os.SystemClock
import java.io.IOException
import java.io.FileOutputStream
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import kotlin.concurrent.thread

class UpdateManager(private val activity: android.app.Activity, private val config: UpdateConfig) {
    private val currentVersion: Long get() {
        val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }
    private val currentName: String get() = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: currentVersion.toString()
    private val client = GitHubClient(activity, config.repository)
    private val repo = client.repositoryUrl
    private val prefs = activity.getSharedPreferences("mykit-update-"+config.repository.replace('/', ':'),0)
    private val vault = SecureStore(activity, "mykit-updater-vault", "mykit-updater-pat-v1")
    private val dir = File(File(activity.cacheDir,"mykit-updates"),config.repository.replace('/', ':'))
    private var running = false
    private var foreground = false
    private var dailyMode = false
    private var manualRequested = false
    private var readyDialog: AlertDialog? = null
    private fun readyFile(): File? {
        val file=File(dir,"verified.apk")
        val version=prefs.getInt("ready_version",0)
        val hash=prefs.getString("ready_hash","") ?: ""
        val size=prefs.getLong("ready_size",0)
        return file.takeIf { version.toLong()>currentVersion && size>0 &&
            hash.matches(Regex("[a-f0-9]{64}")) && it.isFile && it.length()==size }
    }
    /** Host calls on resume/pause; one silent check per local calendar day. */
    fun onHostResumed() {
        dailyMode=true
        foreground=true
        if(running || permissionObserver!=null || readyDialog?.isShowing==true)return
        val today=java.time.LocalDate.now().toString()
        if(prefs.getString("auto_check_day",null)!=today && (!config.requiresToken || hasToken())) {
            prefs.edit().putString("auto_check_day",today).commit()
            update(background=true)
        } else offerReady()
    }
    fun onHostPaused() { foreground=false }
    private fun offerReady() {
        if(!foreground || activity.isFinishing || activity.isDestroyed || readyDialog?.isShowing==true)return
        val apk=readyFile() ?: return
        val version=prefs.getInt("ready_version",0)
        if(prefs.getInt("ready_prompted_version",0)==version)return
        val dialog=AlertDialog.Builder(activity)
            .setTitle("新版已准备好")
            .setMessage(currentName+" → "+config.tagPrefix+version+"\n已下载并校验，可直接安装，无需联网。")
            .setPositiveButton("立刻更新"){_,_->resumeInstall(apk)}
            .setNegativeButton("稍后再更",null).create()
        readyDialog=dialog
        dialog.setOnDismissListener { readyDialog=null }
        dialog.show()
        prefs.edit().putInt("ready_prompted_version",version).apply()
    }
    private data class Transfer(val label:String,val done:Long=0,val total:Long=0,val speed:Long=0)
    private var state=Transfer("检查更新")
    private var target=""
    private var panel:AlertDialog?=null
    private var label:TextView?=null
    private var details:TextView?=null
    private var versionInfo:TextView?=null
    private var bar:ProgressBar?=null
    private fun size(n:Long)=Formatter.formatShortFileSize(activity,n)
    init { recordInstalledVersion() }
    /** Call on host startup, including launches that do not open the updater. */
    fun recordInstalledVersion() {
        val state=InstalledVersionHistory.observe(currentName,prefs.getString("observed_version",null),prefs.getString("previous_version",null))
        if(prefs.getString("observed_version",null)!=state.current || prefs.getString("previous_version",null)!=state.previous)
            prefs.edit().putString("observed_version",state.current).putString("previous_version",state.previous).commit()
    }
    fun versionSummary():String {
        recordInstalledVersion()
        return InstalledVersionHistory.summary(currentName,prefs.getString("previous_version",null))
    }
    private fun render(){
        panel?.setTitle("检查并更新 · "+currentName+(if(target.isEmpty())"" else " → "+target))
        versionInfo?.text=versionSummary()
        label?.text=state.label
        val t=state
        bar?.isIndeterminate=t.total<=0
        if(t.total>0)bar?.progress=(t.done.coerceIn(0L,t.total)*1000L/t.total).toInt()
        details?.text=if(t.total>0){
            val percent=String.format(java.util.Locale.ROOT,"%.1f%%",100.0*t.done/t.total)
            val speed=if(t.speed>0)size(t.speed)+"/s" else "— /s"
            val eta=if(t.speed>0 && t.done<t.total)" · 预计 "+((t.total-t.done+t.speed-1)/t.speed)+" 秒" else ""
            percent+" · "+size(t.done)+" / "+size(t.total)+"\n"+speed+eta
        }else ""
    }
    private fun report(t:Transfer)=activity.runOnUiThread{state=t;render()}
    private fun showProgress(){
        if(activity.isFinishing || activity.isDestroyed)return
        if(panel?.isShowing==true){render();return}
        val box=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=(20*resources.displayMetrics.density).toInt()
            setPadding(pad,pad/2,pad,pad/2)
        }
        versionInfo=TextView(activity).also{box.addView(it)}
        label=TextView(activity).also{box.addView(it)}
        bar=ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply{max=1000}.also{box.addView(it)}
        details=TextView(activity).also{box.addView(it)}
        panel=AlertDialog.Builder(activity).setView(box).create()
        panel?.show();render()
    }
    private fun closeProgress(){panel?.dismiss();panel=null;label=null;bar=null;details=null;versionInfo=null}

    
    private val installPrefs=activity.getSharedPreferences("mykit-install",0)
    private fun token(): String = vault.read(config.repository) ?: ""
    private fun saveToken(value:String) {
        if(value.isBlank()) vault.delete(config.repository) else vault.write(config.repository,value)
    }
    private fun hasToken():Boolean = vault.contains(config.repository)
    /** One user tap authorizes the entire check/download/verify flow; Android owns install confirmation. */
    fun menu() = checkAndUpdate()
    fun checkAndUpdate() {
        recordInstalledVersion()
        if(running){manualRequested=true;showProgress();return}
        // A verified cached target takes precedence over network checks.
        readyFile()?.let { resumeInstall(it); return }
        if(config.requiresToken&&!hasToken()){configure(true);return}
        update()
    }
    fun credentials() = configure(false)
    private fun configure(startUpdate:Boolean) {
        val input=EditText(activity).apply { hint="fine-grained PAT · Contents: Read-only"; inputType=129 }
        AlertDialog.Builder(activity).setTitle("GitHub 私有仓库访问").setMessage("仅授权 ${config.repository} 的 Contents 读取权限。PAT 加密保存在本机。")
            .setView(input).setPositiveButton("保存"){_,_->try{saveToken(input.text.toString().trim());toast("已保存");if(startUpdate && (hasToken() || !config.requiresToken))update()}catch(e:Exception){toast("保存失败")}}
            .setNeutralButton("清除"){_,_->saveToken("");toast("PAT 已清除")}
            .setNegativeButton("取消",null).show()
    }
    private fun toast(s:String)=Toast.makeText(activity,s,Toast.LENGTH_LONG).show()
    private fun open(address:String,pat:String,binary:Boolean,from:Long=0): HttpURLConnection =
        client.open(address, pat, binary, from)
    private fun download(address:String,pat:String,binary:Boolean,file:File,max:Long) {
        val c=open(address,pat,binary)
        try{if(binary && c.contentType?.contains("application/json")==true && !file.name.endsWith(".json"))error("GitHub 返回资产元数据而非下载文件")
        c.inputStream.use{input->file.outputStream().use{out->
            val b=ByteArray(65536);var total=0L
            while(true){val n=input.read(b);if(n<0)break;total+=n;require(total<=max){"下载超过限制"};out.write(b,0,n)}
        }}}finally{c.disconnect()}
    }
    // Digest-bound partial files (MyWork); monotonic 350 ms transfer samples (Replay).
    private fun downloadAsset(address:String,pat:String,file:File,expected:Long,digest:String,label:String){
        require(expected in 1..200L*1024*1024){"资产大小异常"}
        require(digest.matches(Regex("[a-f0-9]{64}"))){"缺少有效 SHA256"}
        val marker=File(file.path+".sha256")
        val identity=digest+":"+expected
        if(!marker.isFile || marker.readText()!=identity || file.length()>expected){
            file.delete();marker.writeText(identity)
        }
        for(attempt in 0..2){
            val have=file.length()
            report(Transfer(label,have,expected))
            try{
                if(have<expected){
                    val c=open(address,pat,true,have)
                    try{
                        if(c.contentType?.contains("application/json")==true)error("GitHub 返回资产元数据而非下载文件")
                        val resumed=c.responseCode==206
                        if(resumed && (have<=0 || c.getHeaderField("Content-Range")!="bytes "+have+"-"+(expected-1)+"/"+expected)){
                            file.delete();throw IOException("服务器返回错误续传区间")
                        }
                        var read=if(resumed)have else 0L
                        val length=c.getContentLengthLong()
                        require(length<0 || length==expected-read){"响应长度不匹配"}
                        var lastBytes=read
                        var lastMs=SystemClock.elapsedRealtime()
                        c.inputStream.use{input->FileOutputStream(file,resumed).use{out->
                            val buffer=ByteArray(65536)
                            while(true){
                                val n=input.read(buffer);if(n<0)break
                                read+=n
                                if(read>expected){throw SecurityException("资产超过预期大小")}
                                out.write(buffer,0,n)
                                val now=SystemClock.elapsedRealtime()
                                val elapsed=now-lastMs
                                if(elapsed>=350 || read==expected){
                                    report(Transfer(label,read,expected,if(elapsed>0)(read-lastBytes)*1000L/elapsed else 0L))
                                    lastBytes=read;lastMs=now
                                }
                            }
                            out.fd.sync()
                        }}
                        if(read!=expected)throw IOException("下载提前中断")
                    }finally{c.disconnect()}
                }
                report(Transfer("校验下载文件…",file.length(),expected))
                if(ApkDeltaPatch.sha256(file)!=digest){
                    file.delete();marker.delete();throw SecurityException("资产 SHA256 不一致")
                }
                return
            }catch(e:SecurityException){
                file.delete(); marker.delete(); throw e
            }catch(e:GitHubClient.HttpError){
                throw e
            }catch(e:IOException){
                if(attempt==2)throw IOException("下载中断，已保留 "+size(file.length())+"；重试将继续下载",e)
                report(Transfer("连接中断，正在重试 "+(attempt+1)+"/2",file.length(),expected))
                Thread.sleep(if(attempt==0)2000L else 5000L)
            }
        }
    }
    private fun clearReady(){
        prefs.edit().remove("ready_hash").remove("ready_size").remove("ready_version").apply()
    }
    private fun verifyApk(apk:File,version:Int,targetSize:Long,targetHash:String){
        require(apk.isFile && apk.length()==targetSize && ApkDeltaPatch.sha256(apk)==targetHash){"APK SHA256 或大小不匹配"}
        val pi=activity.packageManager.getPackageArchiveInfo(apk.absolutePath,0)?:error("无法解析 APK")
        val code=if(Build.VERSION.SDK_INT>=28)pi.longVersionCode else pi.versionCode.toLong()
        require(pi.packageName==activity.packageName && code==version.toLong() && code>currentVersion && cert(apk.absolutePath)==cert()){"包名、版本或签名不匹配"}
    }
    private fun resumeInstall(apk:File){
        if(running)return
        running=true;state=Transfer("重新校验已下载 APK");target="";showProgress()
        thread(name="mykit-verify"){
            var failure:String?=null
            try{verifyApk(apk,prefs.getInt("ready_version",0),prefs.getLong("ready_size",0),prefs.getString("ready_hash","")?:"")}
            catch(e:Exception){clearReady();apk.delete();failure=e.message?:e.javaClass.simpleName}
            activity.runOnUiThread{
                running=false;closeProgress()
                if(!activity.isFinishing && !activity.isDestroyed){
                    if(failure==null)install(apk)
                    else AlertDialog.Builder(activity).setTitle("缓存校验失败").setMessage(failure).setPositiveButton("重新检查"){_,_->update()}.setNegativeButton("关闭",null).show()
                }
            }
        }
    }
    private fun cert(path:String?=null): String {
        val pm=activity.packageManager
        val flags=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pi=if(path==null)pm.getPackageInfo(activity.packageName,flags) else pm.getPackageArchiveInfo(path,flags)?:error("APK 无法解析")
        val signs=if(Build.VERSION.SDK_INT>=28)pi.signingInfo!!.apkContentsSigners else pi.signatures!!
        require(signs.size==1){"签名数量异常"}
        return java.security.MessageDigest.getInstance("SHA-256").digest(signs[0].toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun update(background:Boolean=false){
        if(running){if(!background){manualRequested=true;showProgress()};return}
        manualRequested=!background
        running=true;target="";state=Transfer("获取 GitHub Release…")
        if(!background)showProgress()
        thread(name="mykit-updater"){
            var stage="检查 Release"
            var ready:File?=null
            var failure:String?=null
            var upToDate=false
            try{
                val pat=if(config.requiresToken)token() else runCatching{token()}.getOrDefault("")
                require(!config.requiresToken || pat.isNotBlank()){"请配置 PAT"};dir.mkdirs()
                val mf=File(dir,"manifest.json")
                var release:JSONObject?=null
                fun loadRelease(relative:String):JSONObject=client.getJson(relative,pat)
                fun asset(r:JSONObject,name:String):JSONObject{
                    val assets=r.getJSONArray("assets")
                    for(i in 0 until assets.length()){val a=assets.getJSONObject(i);if(a.getString("name")==name)return a}
                    error("Release 缺少 "+name)
                }
                fun address(a:JSONObject)=repo+"/releases/assets/"+a.getLong("id")+"?download=1"
                fun verifyAsset(a:JSONObject,expected:Long,hash:String){
                    require(a.getLong("size")==expected){"Release 与更新索引大小不一致"}
                    val digest=a.optString("digest").removePrefix("sha256:")
                    if(digest.matches(Regex("[a-f0-9]{64}")))require(digest==hash){"Release 与索引 SHA256 不一致"}
                }
                stage="获取差分索引";report(Transfer(stage))
                val version=config.resolveRelease(
                    direct={
                        download(config.latestManifestUrl(),"",true,mf,1_000_000)
                        val m=JSONObject(mf.readText())
                        config.validateManifest(m.getInt("schema"),m.getInt("target_version_code"),m.getString("apk_asset"))
                    },
                    api={
                        val r=loadRelease("/releases/latest")
                        val v=config.parseVersion(r.getString("tag_name"))
                        release=r
                        if(v.toLong()>currentVersion){
                            val ma=asset(r,config.manifestAsset)
                            download(address(ma),pat,true,mf,1_000_000)
                            verifyAsset(ma,mf.length(),ApkDeltaPatch.sha256(mf))
                        }
                        v
                    }
                )
                activity.runOnUiThread{target=config.tagPrefix+version;render()}
                if(version.toLong()<=currentVersion){upToDate=true;return@thread}
                val m=JSONObject(mf.readText())
                require(config.validateManifest(m.getInt("schema"),m.getInt("target_version_code"),m.getString("apk_asset"))==version){"Release 与更新索引版本不一致"}
                fun fetchAsset(name:String,file:File,expected:Long,hash:String,desc:String){
                    stage=desc
                    require(name.matches(Regex("[A-Za-z0-9_.-]+")) && name!="." && name!=".."){"资产名称无效"}
                    config.resolveRelease(
                        direct={downloadAsset(config.pinnedAssetUrl(version,name),"",file,expected,hash,desc)},
                        api={
                            val r=release ?: loadRelease("/releases/tags/"+config.tagPrefix+version).also{
                                require(config.parseVersion(it.getString("tag_name"))==version){"Release 版本不一致"}
                                release=it
                            }
                            val a=asset(r,name);verifyAsset(a,expected,hash)
                            downloadAsset(address(a),pat,file,expected,hash,desc)
                        }
                    )
                }
                val targetHash=m.getString("target_sha256");require(targetHash.matches(Regex("[a-f0-9]{64}")))
                val targetSize=m.getLong("target_size");require(targetSize in 1..200L*1024*1024)
                val apk=File(dir,"verified.apk")
                val full=File(dir,"full.apk.part")
                val patch=File(dir,"update.btpatch")
                clearReady()
                stage="匹配已安装 APK";report(Transfer(stage))
                val old=File(activity.applicationInfo.sourceDir)
                val oldHash=ApkDeltaPatch.sha256(old)
                val patches=m.getJSONArray("patches")
                var used=apk.isFile && apk.length()==targetSize && ApkDeltaPatch.sha256(apk)==targetHash
                var reason="没有匹配的差分"
                if(!used){
                    apk.delete()
                    // Like Replay, finish an already-started full download instead of restarting a patch.
                    val fullIdentity=File(full.path+".sha256")
                    val resumeFull=full.length() in 1..targetSize && runCatching{
                        fullIdentity.readText()==targetHash+":"+targetSize
                    }.getOrDefault(false)
                    if(resumeFull)reason="继续未完成的完整包"
                    for(i in 0 until (if(resumeFull)0 else patches.length())){
                        val p=patches.getJSONObject(i)
                        if(p.getString("from_sha256")!=oldHash || p.getLong("from_version_code")!=currentVersion)continue
                        val patchSize=p.getLong("bytes")
                        if(patchSize<=0 || patchSize>=targetSize){reason="差分不比完整包小";break}
                        try{
                            fetchAsset(p.getString("asset"),patch,patchSize,p.getString("patch_sha256"),"下载差分包 "+size(patchSize)+"（完整包 "+size(targetSize)+"）")
                            stage="还原差分";report(Transfer("本地还原已签名 APK…"))
                            ApkDeltaPatch.apply(old,patch,apk)
                            used=true
                        }catch(e:GitHubClient.HttpError){
                            apk.delete()
                            if(e.status==404) reason="差分资产不存在" else throw e
                        }catch(e:IOException){
                            apk.delete();throw e
                        }catch(e:Exception){
                            apk.delete();reason="差分不可用："+(e.message?:e.javaClass.simpleName)
                        }
                        break
                    }
                    if(!used){
                        fetchAsset(config.apkAsset,full,targetSize,targetHash,"下载完整 APK "+size(targetSize)+"（"+reason+"）")
                        require(full.renameTo(apk)){"无法保存下载文件"}
                    }
                }
                stage="校验 APK";report(Transfer("验证 APK 大小、SHA256、包名、版本与签名…"))
                verifyApk(apk,version,targetSize,targetHash)
                prefs.edit().putString("ready_hash",targetHash).putLong("ready_size",targetSize).putInt("ready_version",version).apply()
                ready=apk
                patch.delete();File(patch.path+".sha256").delete()
                full.delete();File(full.path+".sha256").delete()
            }catch(e:Exception){
                failure=stage+"：\n"+(e.message?:e.javaClass.simpleName)
            }finally{
                activity.runOnUiThread{
                    running=false;closeProgress()
                    val requested=manualRequested
                    manualRequested=false
                    if(background) {
                        prefs.edit().putString("auto_check_result",when {
                            ready!=null -> "ready"
                            upToDate -> "up_to_date"
                            else -> failure ?: "unknown"
                        }).apply()
                    }
                    if(!activity.isFinishing && !activity.isDestroyed && (!dailyMode || foreground)){
                        val next=ready
                        if(next!=null && requested)install(next)
                        else if(next!=null)offerReady()
                        else if(!requested)offerReady()
                        else if(upToDate)toast("当前已是最新版")
                        else if(failure!=null)AlertDialog.Builder(activity).setTitle("更新失败").setMessage(failure).setPositiveButton("重试"){_,_->update()}.setNegativeButton("关闭",null).apply{if(!config.requiresToken)setNeutralButton("浏览器下载"){_,_->activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(config.latestApkUrl())))}}.show()
                    }
                }
            }
        }
    }
    // Observe only the return from this explicit update's system permission screen.
    // Do not loop or automatically prompt again after the user denies permission.
    private var permissionObserver:android.app.Application.ActivityLifecycleCallbacks?=null
    private fun requestInstallPermission(apk:File){
        if(permissionObserver!=null)return
        val app=activity.application
        val observer=object:android.app.Application.ActivityLifecycleCallbacks{
            override fun onActivityCreated(a:android.app.Activity,b:android.os.Bundle?){}
            override fun onActivityStarted(a:android.app.Activity){}
            override fun onActivityPaused(a:android.app.Activity){}
            override fun onActivityStopped(a:android.app.Activity){}
            override fun onActivitySaveInstanceState(a:android.app.Activity,b:android.os.Bundle){}
            override fun onActivityDestroyed(a:android.app.Activity){if(a===activity)detach()}
            override fun onActivityResumed(a:android.app.Activity){
                if(a!==activity)return
                detach()
                if(Build.VERSION.SDK_INT>=26 && activity.packageManager.canRequestPackageInstalls()){
                    resumeInstall(apk)
                }else toast("未授予安装权限，本次更新未安装")
            }
            private fun detach(){app.unregisterActivityLifecycleCallbacks(this);permissionObserver=null}
        }
        permissionObserver=observer
        app.registerActivityLifecycleCallbacks(observer)
        try{
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.packageName)))
            toast("授权后返回，将自动继续安装")
        }catch(e:Exception){
            app.unregisterActivityLifecycleCallbacks(observer);permissionObserver=null
            toast("无法打开系统安装权限设置："+(e.message?:""))
        }
    }
    private fun openSystemInstaller(apk:File){
        val uri=FileProvider.getUriForFile(activity,activity.packageName+".mykit.updates",apk)
        val intent=Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData=android.content.ClipData.newRawUri("APK",uri)
        activity.startActivity(intent)
    }

    private fun install(apk:File){
        if(!activity.packageManager.canRequestPackageInstalls()){
            requestInstallPermission(apk)
            return
        }
        var sessionId=-1
        try {
            require(apk.isFile && apk.length()>0){"APK 文件不存在"}
            val pm=activity.packageManager
            val pi=pm.getPackageArchiveInfo(apk.absolutePath,0)?:error("APK 无法解析")
            require(pi.packageName==activity.packageName && cert(apk.absolutePath)==cert()){"包名或签名不匹配"}
            val code=if(Build.VERSION.SDK_INT>=28)pi.longVersionCode else pi.versionCode.toLong()
            require(code>currentVersion){"安装包不是更新版本"}
            // For affected hosts open the system installer directly from the foreground screen.
            // If the ROM cannot handle it, keep the session route available as a fallback.
            if(config.preferSystemInstaller&&runCatching{openSystemInstaller(apk)}.isSuccess)return
            val installer=pm.packageInstaller
            val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(activity.packageName)
                setSize(apk.length())
                if(Build.VERSION.SDK_INT>=31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            recordInstalledVersion()
            sessionId=installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk",0,apk.length()).use { out ->
                    apk.inputStream().use { input -> input.copyTo(out,65536) }
                    session.fsync(out)
                }
                val result=Intent(activity,InstallResultReceiver::class.java)
                    .setAction(activity.packageName+".MYKIT_INSTALL_RESULT")
                val flags=PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT>=31) PendingIntent.FLAG_MUTABLE else 0)
                val callback=PendingIntent.getBroadcast(activity,sessionId,result,flags)
                installPrefs.edit().putString("last_result","已提交安装会话 "+sessionId).apply()
                session.commit(callback.intentSender)
            }
        } catch(e:Exception) {
            if(sessionId>=0) try{activity.packageManager.packageInstaller.abandonSession(sessionId)}catch(_:Exception){}
            val detail=e.message?:e.javaClass.simpleName
            installPrefs.edit().putString("last_result",detail).apply()
            AlertDialog.Builder(activity).setTitle("无法提交安装").setMessage(detail).setPositiveButton("确定",null)
                .setNeutralButton("传统安装"){_,_->
                    try{openSystemInstaller(apk)}catch(ex:Exception){toast(ex.message?:"无法打开安装器")}
                }.show()
        }
    }
}

class InstallResultReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action != context.packageName+".MYKIT_INSTALL_RESULT") return
        val status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE)
        val msg=intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?:""
        val prefs=context.getSharedPreferences("mykit-install",0)
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            @Suppress("DEPRECATION")
            val confirmation=if(Build.VERSION.SDK_INT>=33)intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent::class.java) else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if(confirmation!=null)try{
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirmation)
                return
            }catch(e:Exception){
                prefs.edit().putString("last_result","无法打开安装确认："+e.message).apply()
                Toast.makeText(context,"无法打开安装确认，请返回更新菜单",Toast.LENGTH_LONG).show()
                return
            }
        }
        val result="status="+status+" "+msg
        prefs.edit().putString("last_result",result).apply()
        Toast.makeText(context,if(status==PackageInstaller.STATUS_SUCCESS)"安装成功" else "安装失败："+result,Toast.LENGTH_LONG).show()
    }
}


/** Last actually observed installed version, not the previous published release. */
internal object InstalledVersionHistory {
    data class State(val current:String,val previous:String?)
    fun observe(current:String,observed:String?,previous:String?):State {
        val knownPrevious=previous?.takeIf{it.isNotBlank()&&it!=current}
        return State(current,if(observed.isNullOrBlank()||observed==current)knownPrevious else observed)
    }
    fun summary(current:String,previous:String?):String =
        "上次版本："+(previous?.takeIf{it.isNotBlank()&&it!=current}?:"未知（尚无本机记录）")+"  ·  当前版本："+current
}
