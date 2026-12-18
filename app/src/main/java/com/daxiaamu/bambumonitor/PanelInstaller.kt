package com.daxiaamu.bambumonitor

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ApkIdentity(val id:String,val code:Long,val certificates:Set<String>)
@Suppress("DEPRECATION")
private fun PackageInfo.identity():ApkIdentity {
    val certs=if(Build.VERSION.SDK_INT>=28)signingInfo?.apkContentsSigners else signatures
    val code=if(Build.VERSION.SDK_INT>=28)longVersionCode else versionCode.toLong()
    return ApkIdentity(packageName,code,certs.orEmpty().map{it.toByteArray().sha256()}.toSet())
}
internal fun matchesApp(installed:ApkIdentity,apk:ApkIdentity,code:Int)=
    apk.id==installed.id && apk.code==code.toLong() && apk.code>installed.code &&
        apk.certificates.isNotEmpty() && apk.certificates==installed.certificates

@Suppress("DEPRECATION")
private fun verifyIdentity(context:Context,apk:File,code:Int) {
    val flags=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val pm=context.packageManager
    val installed=pm.getPackageInfo(context.packageName,flags).identity()
    val candidate=requireNotNull(pm.getPackageArchiveInfo(apk.absolutePath,flags)).identity()
    require(matchesApp(installed,candidate,code))
}

private suspend fun copyVerified(info:ReleaseInfo,input:InputStream,output:FileOutputStream?,progress:(Int)->Unit) {
    val buffer=ByteArray(65536)
    val digest=MessageDigest.getInstance("SHA-256")
    var count=0L
    var last=0L
    while(true){
        currentCoroutineContext().ensureActive()
        val n=input.read(buffer)
        if(n<0)break
        count+=n
        require(count<=info.size && count<=APK_LIMIT)
        digest.update(buffer,0,n)
        output?.write(buffer,0,n)
        val now=System.nanoTime()
        if(now-last>300_000_000L){
            last=now
            progress((100*count/info.size).toInt().coerceAtMost(99))
        }
    }
    require(count==info.size && MessageDigest.isEqual(digest.digest().hexDigest().toByteArray(),info.sha.toByteArray()))
}

internal suspend fun verifiedFile(dir:File,info:ReleaseInfo,verify:(File)->Unit,
    progress:(Int)->Unit,download:suspend (String,suspend (InputStream)->Unit)->Unit):File {
    dir.mkdirs()
    val target=File(dir,"${info.key}.apk")
    val part=File(dir,"${info.key}.download")
    dir.listFiles()?.filter{it!=target && it.name.matches(Regex("[0-9]+-[a-f0-9]{64}[.](download|apk)"))}?.forEach{it.delete()}
    if(target.exists()){
        try {
            target.inputStream().use { copyVerified(info,it,null){} }
            verify(target)
            return target
        } catch(e:CancellationException){throw e}catch(_:Exception){target.delete()}
    }
    for(url in info.urls){
        try {
            progress(0)
            download(url){ input ->
                FileOutputStream(part).use { out ->
                    copyVerified(info,input,out,progress)
                    out.fd.sync()
                }
            }
            require(part.renameTo(target))
            verify(target)
            return target
        } catch(e:CancellationException){throw e}catch(_:Exception){target.delete()}
        finally { part.delete() }
    }
    error("没有通过校验的安装包")
}

private val downloadLock=Mutex()
internal suspend fun prepareInstall(context:Context,info:ReleaseInfo,progress:(Int)->Unit):Intent=
    withContext(Dispatchers.IO){
        downloadLock.withLock {
            val apk=verifiedFile(File(context.cacheDir,"updates"),info,{verifyIdentity(context,it,info.code)},progress){url,copy->
                val call=updateHttp.newCall(updateRequest(url))
                call.timeout().timeout(3,TimeUnit.MINUTES)
                call.execute().use { response ->
                    require(response.code==200 && response.request.url.isHttps)
                    val body=response.body!!
                    require(body.contentLength() in listOf(-1L,info.size))
                    copy(body.byteStream())
                }
            }
            progress(100)
            val uri=FileProvider.getUriForFile(context,context.packageName+".updates",apk)
            Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
