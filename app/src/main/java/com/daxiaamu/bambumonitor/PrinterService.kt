package com.daxiaamu.bambumonitor

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal data class PrintNotice(val state:String,val percent:Int?=null,val minutes:Int?=null){
    val text get()=buildList {
        add(state)
        percent?.let{add("$it%")}
        minutes?.let{add("剩余 $it 分钟")}
    }.joinToString(" · ")
}

internal fun Link.printNotice():PrintNotice{
    if(!online)return PrintNotice(if(message=="尚未连接")"正在连接打印机" else message)
    val r=report
    return if(r.printing)PrintNotice(r.status,r.progress?.takeIf{it in 0..100},r.left?.takeIf{it>0})
        else PrintNotice(r.status)
}

/** Keep the MQTT session independent of both the activity and the optional camera. */
class PrinterService:Service(){
    private val app get()=application as PanelApp
    private var updates:Job?=null
    override fun onBind(intent:Intent?):IBinder?=null

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        val printer=app.config.value.printer
        if(!printer.ready){
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("printer","打印机连接",NotificationManager.IMPORTANCE_LOW))
        val open=Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending=PendingIntent.getActivity(this,2,open,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun notification(info:PrintNotice)=Notification.Builder(this,"printer").setSmallIcon(R.drawable.logo)
            .setContentTitle("拓竹工作台 · ${info.text}").setContentText("正在监听打印状态 · 点此返回工作台")
            .setContentIntent(pending).setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .apply{
                info.percent?.let{setProgress(100,it,false)}
                if(Build.VERSION.SDK_INT>=31)setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
        val initial=app.bambu.status.value.printNotice()
        try{startForeground(12,notification(initial))}catch(e:Exception){
            app.notice("后台连接启动失败，请在前台使用工作台")
            stopSelf()
            return START_NOT_STICKY
        }
        app.monitoring.value=true
        app.backgroundPolicy()
        app.bambu.connect(printer)
        updates?.cancel()
        updates=app.scope.launch{
            var shown=initial
            app.bambu.status.map{it.printNotice()}.distinctUntilChanged().collect{info->
                if(info!=shown){
                    runCatching{manager.notify(12,notification(info))}.onSuccess{shown=info}
                    delay(1000)
                }
            }
        }
        return START_STICKY
    }
    override fun onDestroy(){
        updates?.cancel()
        app.monitoring.value=false
        app.backgroundPolicy()
        super.onDestroy()
    }
}
