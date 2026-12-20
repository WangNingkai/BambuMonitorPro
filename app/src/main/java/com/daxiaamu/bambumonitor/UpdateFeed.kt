package com.daxiaamu.bambumonitor

import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val REPO="daxiaamu/BambuMonitorPro"
internal const val APK_LIMIT=256L*1024*1024
private const val JSON_LIMIT=1024L*1024
private const val AUTHORITY="api.github.com"
private val shaPattern=Regex("[0-9a-f]{64}")
internal fun ByteArray.hexDigest()=joinToString(""){"%02x".format(it)}
internal fun ByteArray.sha256()=MessageDigest.getInstance("SHA-256").digest(this).hexDigest()

internal fun localPublication(value:String):String?=runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM,FormatStyle.SHORT)
        .withLocale(Locale.getDefault()).withZone(ZoneId.systemDefault()).format(Instant.parse(value))
}.getOrNull()

internal data class ReleaseInfo(val channel:String,val revision:Long,val code:Int,val name:String,
    val boundary:Int,val sha:String,val size:Long,val urls:List<String>,val notes:String,val date:String){
    fun forced(current:Int)=current<=boundary && code>current
    val key get()="$code-$sha"
}
private fun JSONObject.number(key:String):Long {
    val n=get(key)
    require(n is Int || n is Long)
    return (n as Number).toLong()
}
private fun JSONObject.string(key:String)=get(key) as String
internal fun parseRelease(raw:String,channel:String):ReleaseInfo=JSONObject(raw).run {
    require(raw.toByteArray().size<=JSON_LIMIT && number("schemaVersion")==1L &&
        channel in setOf("beta","stable") && string("channel")==channel)
    val revision=number("policyRevision")
    val code=number("versionCode")
    val boundary=number("maxForcedVersionCode")
    val name=string("versionName")
    val sha=string("sha256")
    val bytes=number("size")
    require(revision>0 && code in 1..Int.MAX_VALUE.toLong() && boundary in 0 until code &&
        name.matches(Regex("[a-zA-Z0-9._+-]{1,64}")) && shaPattern.matches(sha) && bytes in 1..APK_LIMIT)
    val array=getJSONArray("urls")
    require(array.length() in 6..24)
    val official="https://github.com/$REPO/releases/download/v$name/BambuMonitorPro-$name.apk"
    val urls=List(array.length()){(array.get(it) as String).toHttpUrl().apply {
        require(isHttps && port==443 && username.isEmpty() && password.isEmpty() && fragment==null &&
            toString().length<2048 && (toString()==official || encodedPath=="/$official" ||
            encodedPath=="/gh/"+official.removePrefix("https://github.com/")))
    }}
    require(urls.last().toString()==official && urls.distinctBy{it.host}.size==urls.size)
    val notes=string("changelog")
    require(notes.length<=65536)
    ReleaseInfo(channel,revision,code.toInt(),name,boundary.toInt(),sha,bytes,urls.map{it.toString()},notes,optString("publishedAt"))
}

internal data class Pointer(val revision:Long,val sha:String) {
    val path get()="updates/manifests/$revision-$sha.json"
}
internal fun parsePointer(raw:String,channel:String,now:Instant):Pointer=JSONObject(raw).run {
    require(number("schemaVersion")==1L && string("channel")==channel && Instant.parse(string("expiresAt"))>now)
    val pointer=Pointer(number("policyRevision"),string("sha256"))
    require(pointer.revision>0 && shaPattern.matches(pointer.sha) && string("manifest")==pointer.path)
    pointer
}
internal fun choosePointer(votes:Map<String,Pointer>,previous:Pointer?):Pointer {
    val authority=votes[AUTHORITY]
    val winner=authority ?: votes.values.maxByOrNull{it.revision} ?: error("No valid metadata")
    val same=votes.filterValues{it.revision==winner.revision}
    require(same.values.all{it==winner} && (previous==null || winner.revision>previous.revision || winner==previous))
    if(authority==null) {
        val families=same.keys.map{ if(it.endsWith(".jsdelivr.net"))"jsdelivr" else it }.distinct()
        require(families.size>=2)
    }
    return winner
}

internal fun updateSource(host:String,path:String)=when(host){
    AUTHORITY -> "https://$host/repos/$REPO/contents/$path?ref=main"
    "raw.githubusercontent.com" -> "https://$host/$REPO/main/$path"
    // Both Statically and jsDelivr accept @main directly. Statically's
    // legacy /main/ URL redirects through HTTP, which the client rejects.
    else -> "https://$host/gh/$REPO@main/$path"
}
internal val updateHttp by lazy {
    OkHttpClient.Builder().connectTimeout(6,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS)
        .followSslRedirects(false).retryOnConnectionFailure(false).build()
}
internal fun updateRequest(url:String)=Request.Builder().url(url.toHttpUrl().newBuilder()
    .addQueryParameter("_ts",System.currentTimeMillis().toString()).build())
    .header("Cache-Control","no-cache").header("User-Agent","BambuMonitorPro/"+BuildConfig.VERSION_NAME)
    .header("Accept",if(url.startsWith("https://api.github.com/")) "application/vnd.github.raw+json" else "*/*").build()

private suspend fun readSource(host:String,path:String):ByteArray=suspendCancellableCoroutine { cont ->
    val call=updateHttp.newCall(updateRequest(updateSource(host,path)))
    call.timeout().timeout(9,TimeUnit.SECONDS)
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(object:Callback{
        override fun onFailure(call:Call,e:IOException){cont.resumeWithException(e)}
        override fun onResponse(call:Call,response:Response){
            val bytes=try {
                response.use {
                    if(it.code!=200)throw IOException("HTTP ${it.code}")
                    require(it.request.url.isHttps)
                    val body=it.body!!
                    require(body.contentLength()<=JSON_LIMIT)
                    val stream=body.source()
                    require(!stream.request(JSON_LIMIT+1))
                    stream.readByteArray()
                }
            } catch(e:Exception){cont.resumeWithException(e);return}
            cont.resume(bytes)
        }
    })
}

internal suspend fun fetchRelease(channel:String,previous:Pointer?):String=coroutineScope {
    val hosts=BuildConfig.UPDATE_HOSTS.split(',')
    val failures=java.util.concurrent.ConcurrentHashMap<String,String>()
    fun failed(host:String,e:Exception):Nothing? {
        // Report only the configured source and status, never response text or URLs.
        failures[host]=e.message?.takeIf{it.matches(Regex("HTTP [0-9]{3}"))} ?: e.javaClass.simpleName
        return null
    }
    val results=Channel<Pair<String,Pointer?>>(hosts.size)
    val jobs=hosts.map { host -> launch {
        val vote=try {
            parsePointer(readSource(host,"updates/$channel.json").decodeToString(),channel,Instant.now())
        }catch(e:CancellationException){throw e}catch(e:Exception){failed(host,e)}
        results.send(host to vote)
    }}
    val votes=mutableMapOf<String,Pointer>()
    suspend fun collect(){
        val (host,p)=results.receive()
        if(p!=null)votes[host]=p
    }
    var remaining=hosts.size
    while(remaining>0 && AUTHORITY !in votes){collect();remaining--}
    withTimeoutOrNull(650L){while(remaining>0){collect();remaining--}}
    jobs.forEach{it.cancel()}
    val pointer=try { choosePointer(votes,previous) } catch(e:Exception){
        android.util.Log.w("PanelUpdate","No agreement for $channel: valid=${votes.keys}, cached=${previous?.revision}, errors=$failures")
        throw e
    }
    // Fetch immutable bytes from any mirror. Only the accepted digest grants authority.
    val bodies=Channel<String?>(hosts.size)
    val downloads=hosts.map { host -> launch {
        val raw=try {
            val bytes=readSource(host,pointer.path)
            require(bytes.sha256()==pointer.sha)
            bytes.decodeToString(throwOnInvalidSequence=true)
        }catch(e:CancellationException){throw e}catch(e:Exception){failed(host,e)}
        bodies.send(raw)
    }}
    repeat(hosts.size){
        val body=bodies.receive()
        if(body!=null){
            downloads.forEach{it.cancel()}
            require(parseRelease(body,channel).revision==pointer.revision)
            return@coroutineScope body
        }
    }
    android.util.Log.w("PanelUpdate","Manifest unavailable for $channel: $failures")
    error("No verified manifest")
}
