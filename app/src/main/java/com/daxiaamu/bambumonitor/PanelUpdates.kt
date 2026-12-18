package com.daxiaamu.bambumonitor

import android.app.job.*
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

internal data class UpdateState(val latest:ReleaseInfo?=null,val read:Int=0,
    val checking:Boolean=false,val status:String=""){
    val unread get()=latest?.let{it.code!=read}==true
}

internal class PanelUpdates(context:Context,private val scope:CoroutineScope,
    private val fetch:suspend (String,Pointer?)->String=::fetchRelease) {
    private val prefs=context.getSharedPreferences("github_updates",0)
    private val channels=if(BuildConfig.VERSION_NAME.contains("beta",true))listOf("stable","beta") else listOf("stable")
    private fun saved(channel:String)=prefs.getString(channel,null)?.let { raw ->
        runCatching { parseRelease(raw,channel) }.getOrNull()
    }
    private val known=channels.mapNotNull(::saved).associateBy{it.channel}.toMutableMap()
    private fun latest()=known.values.filter{it.code>BuildConfig.VERSION_CODE}.maxByOrNull{it.code}
    private val data=MutableStateFlow(UpdateState(latest(),prefs.getInt("read",0)))
    val state=data.asStateFlow()
    private var session:Deferred<Result<ReleaseInfo?>>?=null
    private var started=false

    fun start(context:Context){
        if(started)return
        started=true
        val scheduler=context.getSystemService(JobScheduler::class.java)
        val interval=TimeUnit.HOURS.toMillis(6)
        runCatching {
            if(scheduler.getPendingJob(6201)?.intervalMillis!=interval){
                scheduler.schedule(JobInfo.Builder(6201,ComponentName(context,UpdateJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(interval).setPersisted(true).build())
            }
        }
        val connectivity=context.getSystemService(android.net.ConnectivityManager::class.java)
        scope.launch {
            delay(2000)
            if(connectivity.activeNetwork!=null && session==null)check(false)
        }
    }

    // All callers enter on Main. Cancelling a page only detaches its waiter.
    suspend fun check(manual:Boolean):Result<ReleaseInfo?> {
        val active=session?.takeUnless{it.isCompleted} ?: scope.async(start=CoroutineStart.LAZY){
            data.value=data.value.copy(checking=true,status="")
            try{
                var valid=false
                for(channel in channels){
                    val old=known[channel]
                    val previous=old?.let{Pointer(it.revision,prefs.getString(channel,null)!!.toByteArray().sha256())}
                    try {
                        val (raw,release)=withContext(Dispatchers.IO){
                            val content=fetch(channel,previous)
                            content to parseRelease(content,channel)
                        }
                        require(old==null || (release.code>=old.code && (release.revision>old.revision ||
                            (release==old && release.revision==old.revision))))
                        prefs.edit().putString(channel,raw).apply()
                        known[channel]=release
                        valid=true
                    } catch(e:CancellationException){throw e}catch(_:Exception){continue}
                }
                data.value=data.value.copy(latest=latest())
                if(valid) Result.success(latest()) else Result.failure<ReleaseInfo?>(IllegalStateException("Update unavailable"))
            } finally {data.value=data.value.copy(checking=false)}
        }.also{session=it}
        val result=active.await()
        if(manual)data.value=data.value.copy(status=when {
            result.isFailure -> "检查失败，请稍后重试"
            result.getOrNull()==null -> "已是最新版"
            else -> ""
        })
        return result
    }
    fun read(info:ReleaseInfo){
        prefs.edit().putInt("read",info.code).apply()
        data.value=data.value.copy(read=info.code)
    }
}

class UpdateJob:JobService(){
    private var waiter:Job?=null
    override fun onStartJob(params:JobParameters):Boolean {
        val app=application as PanelApp
        waiter=app.scope.launch {
            app.updates.check(false)
            jobFinished(params,false)
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean {
        waiter?.cancel()
        return false
    }
}
