package com.daxiaamu.bambumonitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.*

fun now()=SystemClock.elapsedRealtime()
data class Link(val report:Report=Report(),val online:Boolean=false,val message:String="尚未连接",val at:Long=0)
data class Frame(val bitmap:Bitmap?=null,val note:String="连接相机中")

object Commands {
    private val seq=AtomicInteger(1000)
    internal fun next()=seq.incrementAndGet().toString()
    fun make(cmd:String, arg:String=""):String {
        val data=json("sequence_id" to next(),"command" to cmd)
        val group=when(cmd){
            "pushall" -> "pushing"
            "ledctrl" -> {
                require(arg=="on" || arg=="off")
                data.put("led_node","chamber_light").put("led_mode",arg).put("led_on_time",500)
                    .put("led_off_time",500).put("loop_times",0).put("interval_time",0)
                "system"
            }
            "pause","resume","stop","print_speed" -> {
                if(cmd=="print_speed") require(arg in listOf("1","2","3","4"))
                data.put("param",arg)
                "print"
            }
            else -> error("不支持的操作")
        }
        return json(group to data).toString()
    }
    fun cameraAuth(code:String):ByteArray = ByteBuffer.allocate(80).order(LITTLE_ENDIAN).apply {
        putInt(64);putInt(0x3000);position(16);put("bblp".toByteArray());position(48);put(code.toByteArray())
    }.array()
    fun jpeg(stream:DataInputStream):ByteArray {
        val header=ByteArray(16).also { stream.readFully(it) }
        val size=ByteBuffer.wrap(header).order(LITTLE_ENDIAN).int
        check(size in 4..4_194_304)
        return ByteArray(size).also {
            stream.readFully(it)
            check(it[0].toInt()==-1 && it[1].toInt()==-40 && it[size-2].toInt()==-1 && it.last().toInt()==-39)
        }
    }
}

class Bambu(private val context:Context,private val scope:CoroutineScope) {
    val status=MutableStateFlow(Link())
    val frame=MutableStateFlow(Frame())
    private val pins=context.getSharedPreferences("printer_certs",0)
    @Volatile private var current: MqttClient?=null
    @Volatile private var printer=Printer()
    private var worker:Job?=null
    private var video:Job?=null
    @Volatile private var generation=0
    @Volatile private var videoGeneration=0

    // Printer services use private certificates. Keep separate first-use pins for both ports.
    private fun tls(c:Printer, port:Int):SSLSocketFactory {
        val key="${c.serial}:$port"
        val trust=object:X509TrustManager {
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain:Array<X509Certificate>,authType:String):Unit=throw CertificateException()
            override fun checkServerTrusted(chain:Array<X509Certificate>,authType:String) {
                val serial=PrinterDiscovery.parseSubject(chain.first().subjectX500Principal.name)
                if(port in listOf(8883,990) && serial!=null && !serial.equals(c.serial,true)) throw CertificateException("SN 不匹配")
                val hash=MessageDigest.getInstance("SHA-256").digest(chain.first().encoded)
                    .joinToString(""){"%02x".format(it)}
                synchronized(pins) {
                    val prev=pins.getString(key,null)
                    if(prev!=null && hash!=prev) throw CertificateException("证书变更")
                    if(prev==null && !pins.edit().putString(key,hash).commit()) throw CertificateException()
                }
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null,arrayOf(trust),null) }.socketFactory
    }

    fun resetPins() {
        disconnect()
        pins.edit().clear().apply()
    }
    fun disconnect(){
        generation++;worker?.cancel();worker=null; current=null; camera(false)
        status.value=Link()
    }
    fun connect(c:Printer){
        if(c==printer && worker?.isActive==true) return
        disconnect()
        printer=c
        if(!c.ready) return
        val g=generation
        worker=scope.launch(Dispatchers.IO) {
            var wait=2L
            while(isActive && g==generation) {
                val client=MqttClient("ssl://${c.ip}:8883","Panel"+UUID.randomUUID().toString().take(12),MemoryPersistence())
                client.timeToWait=10000
                var last=0L
                var report=Report()
                val inbox=kotlinx.coroutines.channels.Channel<JSONObject>(128)
                fun update(v:Link){
                    if(g!=generation)return
                    // Keep the last readings on screen through transient reconnects,
                    // but leave them offline. Rebuild telemetry from scratch on connect.
                    status.value=if(v.online)v else v.copy(report=status.value.report)
                }
                try {
                    update(Link(message="正在连接"))
                    client.setCallback(object:MqttCallback {
                        override fun connectionLost(cause:Throwable?){inbox.close()}
                        override fun deliveryComplete(token:IMqttDeliveryToken?){}
                        override fun messageArrived(topic:String,msg:MqttMessage) {
                            val p=runCatching { JSONObject(String(msg.payload)).optJSONObject("print") }.getOrNull() ?: return
                            if(p.optString("command")=="push_status" || p.has("gcode_state") || p.has("ams")) {
                                if(inbox.trySend(p).isFailure) inbox.close()
                            } else if((p.optString("result").equals("fail",true) || p.optInt("reason",0)!=0) && g==generation) {
                                (context as PanelApp).notice("指令被拒绝，请检查局域网控制权限")
                            }
                        }
                    })
                    client.connect(MqttConnectOptions().apply {
                        userName="bblp";password=c.code.toCharArray();connectionTimeout=7;keepAliveInterval=20
                        socketFactory=tls(c,8883)
                        setHttpsHostnameVerificationEnabled(false)
                    })
                    client.subscribe("device/${c.serial}/report",0)
                    if(g!=generation) break
                    current=client
                    update(Link(message="等待打印机上报"))
                    var asked=0L
                    val start=now()
                    while(isActive && client.isConnected) {
                        if(needsReport(now(),last,asked)) {
                            publish(client,c,"pushall","");asked=now()
                        }
                        val entry=withTimeoutOrNull(1000){ inbox.receiveCatching() }
                        if(entry?.isClosed==true) break
                        entry?.getOrNull()?.let {
                            report=report.merge(it);last=now();wait=2
                            update(Link(report,true,"已连接",last))
                        }
                        if(now()-(if(last==0L) start else last)>35000) break
                    }
                    update(Link(message="未收到数据，请检查网络或重新查找打印机"))
                } catch(e:Exception) {
                    val reasons=generateSequence<Throwable>(e){it.cause}.take(6).toList()
                    val msg=when {
                        reasons.any{ it.message=="SN 不匹配" } -> "设备不匹配，请重新查找打印机"
                        reasons.any{ it is CertificateException } -> "证书变化，请核对设备"
                        e is MqttException && e.reasonCode in 4..5 -> "访问码错误或未授权"
                        else -> "无法连接，正在重试"
                    }
                    update(Link(message=msg))
                } finally {
                    inbox.close()
                    if(g==generation) current=null
                    runCatching { client.disconnectForcibly(0,500,false) }
                    runCatching { client.close(true) }
                }
                delay(wait*1000);wait=(wait*2).coerceAtMost(30)
            }
        }
    }
    private fun publish(client:MqttClient,c:Printer,cmd:String,arg:String){
        client.publish("device/${c.serial}/request",Commands.make(cmd,arg).toByteArray(),0,false)
    }
    suspend fun send(cmd:String,arg:String)=withContext(Dispatchers.IO) {
        val c=printer
        val client=checkNotNull(current)
        val link=status.value
        check(link.staleBlock(now())==null)
        when(cmd) {
            "pause","print_speed" -> check(link.report.state=="RUNNING")
            "resume" -> check(link.report.state=="PAUSE")
            "stop" -> check(link.report.printing)
        }
        publish(client,c,cmd,arg)
    }
    internal val manualUntil=MutableStateFlow(0L)
    private val sending=java.util.concurrent.atomic.AtomicBoolean(false)
    internal suspend fun operate(action:Manual) {
        val session=current ?: throw DeviceError("请先连接打印机")
        val device=printer
        val requested=now()
        if(!sending.compareAndSet(false,true))throw DeviceError("上一条指令正在发送")
        try {
            withContext(Dispatchers.IO) {
                val link=status.value
                val time=now()
                if(session!==current || !session.isConnected || time-requested>1500 ||
                    !(context as PanelApp).foreground.value || context.black.value)
                    throw DeviceError("连接状态变化，请重新操作")
                if(!device.serial.startsWith("01P",true))throw DeviceError("仅支持 P1S 手动控制")
                if(time<manualUntil.value)throw DeviceError("请等待上一次操作完成")
                (link.staleBlock(time) ?: action.blocked(link.report))?.let{throw DeviceError(it)}
                val packet=action.packet(link.report,Commands.next())
                manualUntil.value=time+action.holdMs
                session.publish("device/${device.serial}/request",packet.toByteArray(),0,false)
            }
        }finally{sending.set(false)}
    }
    internal fun card():SdCard{
        val p=printer
        if(current?.isConnected!=true || !status.value.online || !p.serial.startsWith("01P",true))
            throw DeviceError("请先连接 P1S")
        return SdCard(p,tls(p,990))
    }
    internal suspend fun startPrint(plan:PrintPlan,expected:Printer)=withContext(Dispatchers.IO){
        val session=current ?: throw DeviceError("请先连接打印机")
        if(expected!=printer || !sending.compareAndSet(false,true))throw DeviceError("连接或操作状态变化，请重试")
        try{
            val time=now()
            val live=card().list(plan.item.parent).singleOrNull{it.path==plan.item.path}
            if(live!=plan.item)throw DeviceError("文件已变化，请刷新后重新选择")
            ensureActive()
            val t=now()
            val link=status.value
            if(session!==current || !session.isConnected || printer!=expected || t-time>15000 ||
                !(context as PanelApp).foreground.value || context.black.value)throw DeviceError("确认已失效，请重新检查任务")
            if(t<manualUntil.value)throw DeviceError("请等待上一次操作完成")
            (link.controlBlock(t) ?: plan.blocked(link.report))?.let{throw DeviceError(it)}
            val payload=plan.packet(link.report,Commands.next())
            manualUntil.value=t+30000L
            session.publish("device/${expected.serial}/request",payload.toByteArray(),0,false)
        }finally{sending.set(false)}
    }
    fun camera(show:Boolean){
        if(show && video?.isActive==true) return
        videoGeneration++;video?.cancel();video=null;frame.value=Frame()
        val g=videoGeneration
        val c=printer
        if(!show || !c.ready) return
        video=scope.launch(Dispatchers.IO){
            while(isActive) {
                try {
                    (tls(c,6000).createSocket() as SSLSocket).use { s ->
                        s.soTimeout=9000
                        s.connect(InetSocketAddress(c.ip,6000),6000)
                        s.startHandshake()
                        s.outputStream.write(Commands.cameraAuth(c.code))
                        val input=DataInputStream(s.inputStream.buffered())
                        while(isActive){
                            val bytes=Commands.jpeg(input)
                            val size=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                            BitmapFactory.decodeByteArray(bytes,0,bytes.size,size)
                            check(size.outWidth in 1..2560 && size.outHeight in 1..1440)
                            val bmp=checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
                            if(g==videoGeneration) frame.value=Frame(bmp,"实时")
                        }
                    }
                } catch(e:Exception) {
                    if(g==videoGeneration) frame.value=Frame(note="相机无响应 · 正在重连")
                    delay(5000)
                }
            }
        }
    }
}
