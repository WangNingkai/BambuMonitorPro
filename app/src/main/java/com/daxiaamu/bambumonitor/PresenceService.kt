package com.daxiaamu.bambumonitor

import android.app.*
import android.app.admin.DeviceAdminReceiver
import android.content.Intent
import android.os.PowerManager
import android.util.Size
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.*

class PanelAdmin:DeviceAdminReceiver()

class PresenceService:LifecycleService() {
    private val app get()=application as PanelApp
    private val power get()=getSystemService(PowerManager::class.java)
    private var camera:ProcessCameraProvider?=null
    private var detector:Segmenter?=null
    private val person=PersonPresence()
    private val displays get()=getSystemService(DisplayManager::class.java)
    private val rotation get()=displays.getDisplay(Display.DEFAULT_DISPLAY).rotation
    private var analysis:ImageAnalysis?=null
    // A 180° flip between the two landscape positions can leave the activity intact.
    private val displayListener=object:DisplayManager.DisplayListener {
        override fun onDisplayChanged(id:Int){
            if(id==Display.DEFAULT_DISPLAY && power.isInteractive) analysis?.targetRotation=rotation
        }
        override fun onDisplayAdded(id:Int){}
        override fun onDisplayRemoved(id:Int){}
    }
    private var keep:PowerManager.WakeLock?=null
    private var timer=PresenceTimer(now())
    private var lastOk=now()
    private var lastTry=0L
    private var running=false
    private var done=false

    override fun onCreate(){
        super.onCreate()
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("presence","人体检测",NotificationManager.IMPORTANCE_LOW))
        val pi=PendingIntent.getActivity(this,1,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val note=Notification.Builder(this,"presence").setSmallIcon(R.drawable.logo).setContentTitle("拓竹工作台")
            .setContentText("前摄正在本机检测人体 · 点击返回工作台").setContentIntent(pi).setOngoing(true).build()
        try {
            startForeground(11,note)
            app.sensorActive=true
            app.backgroundPolicy()
            app.cameraNote.value="正在启动前摄"
            detector=Segmentation.getClient(SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE).enableRawSizeMask().build())
            val future=ProcessCameraProvider.getInstance(this)
            val main=ContextCompat.getMainExecutor(this)
            future.addListener({
                if(!done) runCatching {
                    val provider=future.get()
                    camera=provider
                    val analyzer=ImageAnalysis.Builder().setTargetRotation(rotation).setTargetResolution(Size(640,480))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    analysis=analyzer
                    displays.registerDisplayListener(displayListener,null)
                    analyzer.setAnalyzer(main,::analyze)
                    provider.bindToLifecycle(this,CameraSelector.DEFAULT_FRONT_CAMERA,analyzer)
                    timer=PresenceTimer(now())
                }.onFailure { fail() }
            },main)
            lifecycleScope.launch {
                while(isActive){
                    delay(1500)
                    if(!app.asleep && keep?.isHeld==true) keep?.release()
                    if(now()-lastOk>10000) {
                        app.cameraNote.value="前摄无画面，联动已暂停"
                        app.person.value=null; app.black.value=false
                        timer=PresenceTimer(now())
                    }
                }
            }
        } catch(e:Exception){fail()}
    }

    private fun fail(){
        app.cameraNote.value="前摄不可用，请检查权限后重试"
        stopSelf()
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun analyze(frame:ImageProxy) {
        val image=frame.image
        val client=detector
        if(done || running || image==null || client==null || now()-lastTry<650){
            frame.close();return
        }
        lastTry=now();running=true
        try {
            val input=InputImage.fromMediaImage(image,frame.imageInfo.rotationDegrees)
            client.process(input).continueWith(Dispatchers.Default.asExecutor()) { task ->
                val mask=task.result
                person.detect(mask.buffer,mask.width,mask.height,now())
            }.addOnCompleteListener { result ->
                running=false;frame.close()
                if(!done && now()-lastTry<5000 && result.isSuccessful && app.config.value.detect){
                    val found=result.result ?: return@addOnCompleteListener
                    lastOk=now()
                    presence(found)
                }
            }
        }catch(e:Exception){ running=false;frame.close();fail() }
    }

    @Suppress("DEPRECATION")
    private fun presence(found:Boolean){
        val cfg=app.config.value
        val seen=timer.frame(lastOk,found)
        app.person.value=seen
        app.cameraNote.value=when {
            seen==false || timer.screenDue(lastOk,0L,cfg.screenDelay) -> "无人"
            seen==true -> "有人"
            else -> "检测中"
        }
        if(found) {
            app.black.value=false
            if(app.asleep) {
                runCatching {
                    if(!power.isInteractive) power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                        "BambuPanel:person").acquire(4500L)
                }
                app.asleep=false
                keep?.let { if(it.isHeld) it.release() }
                lifecycleScope.launch {
                    delay(6500)
                    if(!app.visible && !app.asleep) app.backgroundPolicy()
                }
            }
            return
        }
        if(!app.visible || app.black.value || app.asleep) return
        if(!timer.screenDue(lastOk,app.touched,cfg.screenDelay)) return
        app.black.value=true
        if(cfg.lock && app.authorized) {
            runCatching {
                app.asleep=true
                keep=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"BambuPanel:camera").apply { acquire() }
                app.policy.lockNow()
            }.onFailure {
                app.asleep=false
                keep?.let { if(it.isHeld) it.release() }
                app.notice("锁屏不可用，已改为黑屏")
            }
        }
    }
    override fun onDestroy(){
        done=true
        displays.unregisterDisplayListener(displayListener)
        analysis=null
        camera?.unbindAll()
        detector?.close()
        keep?.let { if(it.isHeld) it.release() }
        app.sensorActive=false
        app.asleep=false
        app.backgroundPolicy()
        app.person.value=null
        app.black.value=false
        super.onDestroy()
    }
}
