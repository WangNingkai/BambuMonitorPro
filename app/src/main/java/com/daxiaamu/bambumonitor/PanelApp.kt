package com.daxiaamu.bambumonitor

import android.Manifest
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.PackageManager

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private class Vault(context:Context) {
    private val prefs=context.getSharedPreferences("panel",0)
    private val alias="panel.config.v1"
    private val key:SecretKey by lazy {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(alias,null) as? SecretKey ?: KeyGenerator.getInstance("AES","AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    fun save(c:Config) {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key)
        val bytes=cipher.iv+cipher.doFinal(c.encode().toByteArray())
        prefs.edit().putString("sealed",Base64.getEncoder().encodeToString(bytes)).apply()
    }
    fun load():Config {
        val raw=prefs.getString("sealed",null)?:return Config()
        val bytes=Base64.getDecoder().decode(raw)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,bytes.copyOf(12)))
        return Config.decode(String(cipher.doFinal(bytes,12,bytes.size-12)))
    }
}
data class Reading(val on:Boolean?=null,val busy:Boolean=false,val note:String="等待同步")
private class Routine {
    val engine=Automation()
    var last:Boolean?=null
    var nextRead=0L
    var retry=0L
    var lastDesired:Boolean?=null
}
class PanelApp:Application() {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    val config=MutableStateFlow(Config())
    val readings=MutableStateFlow(mapOf<String,Reading>())
    val face=MutableStateFlow<Boolean?>(null)
    val cameraNote=MutableStateFlow("未启用")
    val black=MutableStateFlow(false)
    val bambu by lazy { Bambu(this,scope) }
    private val vault by lazy { Vault(this) }
    private val routines=mutableMapOf<String,Routine>()
    private val intent get()=Intent(this,PresenceService::class.java)
    val foreground=MutableStateFlow(false)
    var visible=false
    var asleep=false
    var touched=0L
    var sensorActive=false
    private var active=false
    private var pendingStop:Job?=null
    val admin get()=ComponentName(this,PanelAdmin::class.java)
    val policy get()=getSystemService(DevicePolicyManager::class.java)
    val authorized get()=policy.isAdminActive(admin)
    override fun onCreate() {
        super.onCreate()
        config.value=runCatching { vault.load() }.getOrElse { notice("本机密钥不可用，请重新配置");Config() }
        scope.launch {
            while(isActive){
                if(active) tick()
                delay(1000)
            }
        }
    }
    fun notice(msg:String){ scope.launch { Toast.makeText(this@PanelApp,msg,Toast.LENGTH_SHORT).show() } }
    fun save(next:Config):Boolean {
        try { vault.save(next) } catch(e:Exception){notice("系统安全存储不可用，未保存");return false}
        val old=config.value
        val unchanged=next.devices.filter { it in old.devices && when(it.route){
            Route.HA -> next.haToken==old.haToken && next.haUrl==old.haUrl
            Route.MI -> next.mi==old.mi
            Route.LAN -> true
        } && !(it.rule==Rule.AMS && next.printer!=old.printer) }.map { it.key }.toSet()
        routines.keys.retainAll(unchanged)
        readings.value=readings.value.filterKeys { it in unchanged }
        config.value=next
        if(active) bambu.connect(next.printer)
        if(next.detect!=old.detect) sensor()
        return true
    }
    fun resumePanel(){
        pendingStop?.cancel()
        visible=true; active=true; asleep=false; foreground.value=true
        touch()
        bambu.connect(config.value.printer)
        sensor()
    }
    fun leavePanel(){
        visible=false; foreground.value=false
        pendingStop=scope.launch {
            delay(1400)
            if(!visible && !asleep) {
                active=false
                stopService(intent)
                bambu.disconnect()
                face.value=null
                black.value=false
                cameraNote.value="已暂停"
            }
        }
    }
    fun touch(){ touched=now();black.value=false }
    fun sensor(){
        if(!config.value.detect){
            stopService(intent);face.value=null;black.value=false;cameraNote.value="未启用"
        } else if(visible && !sensorActive) {
            if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED) {
                cameraNote.value="缺少相机权限";return
            }
            runCatching { startForegroundService(intent) }.onFailure { cameraNote.value="启动失败，请重新开启" }
        }
    }
    fun command(cmd:String,arg:String=""){
        scope.launch {
            runCatching { bambu.send(cmd,arg) }.onSuccess { notice("已发送，等待打印机反馈") }
                .onFailure { notice("发送失败，请检查连接和打印状态") }
        }
    }
    private fun tick(){
        val link=bambu.status.value
        val report=link.report.takeIf { link.online && now()-link.at<35000 }
        config.value.devices.forEach { d ->
            val r=routines.getOrPut(d.key){Routine()}
            val desired=r.engine.decide(d,now(),face.value,report)
            if(desired!=null && desired!=r.lastDesired) {
                r.retry=0L
                r.lastDesired=desired
            }
            if(readings.value[d.key]?.busy==true) return@forEach
            if(desired!=null && desired!=r.last && now()>=r.retry) {
                sync(d,desired,true)
            } else if(now()>=r.nextRead) sync(d)
        }
    }
    fun sync(d:Device,value:Boolean?=null,automatic:Boolean=false) {
        val cfg=config.value
        if(d !in cfg.devices) return
        val r=routines.getOrPut(d.key){ Routine() }
        val old=readings.value[d.key]?:Reading()
        if(old.busy) return
        if(!automatic && value!=null) r.last=r.lastDesired
        fun show(v:Reading) { readings.value=readings.value+(d.key to v) }
        show(old.copy(busy=true))
        scope.launch {
            val result=runCatching { withContext(Dispatchers.IO){
                val on=operate(cfg,d,value)
                if(value!=null && d.route!=Route.HA){
                    delay(800)
                    operate(cfg,d)
                } else on
            } }
            if(routines[d.key]!==r) return@launch
            r.nextRead=now()+if(d.route==Route.MI) 60000 else 20000
            result.onSuccess { state ->
                if(value!=null && state!=value) {
                    show(Reading(state,note="状态未同步"))
                    r.retry=now()+15000
                } else {
                    if(automatic) r.last=value
                    r.retry=0
                    show(Reading(state,note=""))
                }
            }.onFailure {
                r.retry=now()+30000
                show(Reading(note=it.explain()))
            }
        }
    }
}
