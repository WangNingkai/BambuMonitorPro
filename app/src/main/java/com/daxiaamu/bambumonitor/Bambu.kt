package com.daxiaamu.bambumonitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
data class LampRequest(val target:Boolean, val sentAt:Long=Long.MAX_VALUE, val verifyAt:Long?=null) {
    // Old snapshots can arrive during actuation, including the first pushall reply.
    // A contrary value only settles the switch after a timeout and a fresh read.
    fun confirmed(light:Boolean?,receivedAt:Long):Boolean {
        if(light==null || receivedAt<sentAt)return false
        return light==target || (verifyAt!=null && receivedAt>=verifyAt)
    }
}
data class FanRequest(val target:Int,val sentAt:Long=Long.MAX_VALUE,val verifyAt:Long?=null){
    fun confirmed(actual:Int?,at:Long):Boolean {
        if(actual==null || at<sentAt)return false
        // The legacy 15-step reading may be half a step off the requested percentage.
        return actual==target || (actual>0 && target>0 && kotlin.math.abs(actual-target)<=4) ||
            (verifyAt!=null && at>=verifyAt)
    }
}

data class Link(val report:Report=Report(),val online:Boolean=false,val message:String="尚未连接",val at:Long=0,
                val lampRequest:LampRequest?=null,val fanRequests:Map<Int,FanRequest> = emptyMap()) {
    fun shownFan(index:Int)=fanRequests[index]?.target ?: report.fans[index]
    internal fun setFan(index:Int,expected:FanRequest?,next:FanRequest?):Link {
        if(fanRequests[index]!==expected)return this
        return copy(fanRequests=if(next==null)fanRequests-index else fanRequests+(index to next))
    }
    val lamp:Reading get()=Reading(report.light,busy=lampRequest!=null,note="",
        pending=lampRequest?.target)
    internal fun startLamp(target:Boolean):Link? {
        if(!online || lampRequest!=null || report.light==null || report.light==target)return null
        return copy(lampRequest=LampRequest(target))
    }
    // Only a new, explicit lamp value counts. Other P1S deltas retain the previous value.
    internal fun receive(next:Report,light:Boolean?,receivedAt:Long,fanUpdate:List<Int?> = emptyList()):Link {
        val pending=lampRequest?.takeUnless { it.confirmed(light,receivedAt) }
        val fans=if(fanRequests.isEmpty())fanRequests else fanRequests.filterNot { (index,request)->
            request.confirmed(fanUpdate.getOrNull(index),receivedAt)
        }
        return Link(next,true,"已连接",receivedAt,pending,fans)
    }
}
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
    internal val directories=DirectoryCache()
    val frame=MutableStateFlow(Frame())
    internal val sourceLock=Mutex()
    private val stockPrefs=context.getSharedPreferences("ams_inventory",0)
    @Volatile internal var stock:FilamentBook?=null
        private set
    private var pendingUsage:Job?=null
    private var nextAttempt=0L
    private var lastUsageRun=-1L
    private val records=context.getSharedPreferences("print_times",0)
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
        pendingUsage?.cancel();pendingUsage=null;nextAttempt=0L;stock=null
        directories.clear()
        status.value=Link()
    }
    fun connect(c:Printer){
        if(c==printer && worker?.isActive==true) return
        disconnect()
        printer=c
        if(!c.ready) return
        val g=generation
        val source=fingerprint(c.serial.uppercase())
        val book=FilamentBook(stockPrefs.getString(source,null)){json->
            if(g==generation)stockPrefs.edit().putString(source,json).apply()
        }
        stock=book
        worker=scope.launch(Dispatchers.IO) {
            var wait=2L
            while(isActive && g==generation) {
                val client=MqttClient("ssl://${c.ip}:8883","Panel"+UUID.randomUUID().toString().take(12),MemoryPersistence())
                client.timeToWait=10000
                var last=0L
                var report=Report(kind=c.kind,rack=c.rack,connectionId=g)
                val key=fingerprint(c.serial.uppercase())
                val tracker=PrintTracker(records.getString(key,null),System.currentTimeMillis()){ value->
                    if(g==generation)records.edit().putString(key,value).apply()
                }
                val inbox=kotlinx.coroutines.channels.Channel<Pair<JSONObject,Long>>(128)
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
                            if(p.optString("command")=="push_status" || p.has("gcode_state") || p.has("ams") || p.has("lights_report") || p.has("home_flag") || p.has("fan_gear") ||
                                p.has("chamber_temper") || p.optJSONObject("device")?.has("ctc")==true) {
                                if(inbox.trySend(p to now()).isFailure) inbox.close()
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
                    update(Link(message="正在获取数据"))
                    var asked=0L
                    val start=now()
                    while(isActive && client.isConnected) {
                        if(needsReport(now(),last,asked)) {
                            publish(client,c,"pushall","");asked=now()
                        }
                        val entry=withTimeoutOrNull(1000){ inbox.receiveCatching() }
                        if(entry?.isClosed==true) break
                        entry?.getOrNull()?.let { (delta,receivedAt)->
                            val fanUpdate=delta.fanReadings()
                            val next=report.merge(delta,fanUpdate,p1s=c.kind==PrinterKind.P1S)
                            val at=System.currentTimeMillis()-(now()-receivedAt)
                            val timing=tracker.update(next,delta,at,last!=0L && receivedAt-last in 0L..12_000L)
                            report=next.copy(timing=timing)
                            last=receivedAt;wait=2
                            val light=delta.chamberLight()
                            if(g==generation)synchronized(book){
                                book.observe(report,receivedAt)
                                val decorated=book.decorate(report)
                                status.update { old -> if(g==generation)old.receive(decorated,light,receivedAt,fanUpdate) else old }
                                if(book.runId()!=lastUsageRun){
                                    pendingUsage?.cancel()
                                    lastUsageRun=book.runId()
                                    nextAttempt=0
                                }
                                if(book.needsUsage() && now()>=nextAttempt && pendingUsage?.isActive!=true)
                                    retrieveUsage(book,report.modelKey(),c)
                            }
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
    // Claim before launching IO. All three entry points share the same lock.
    internal fun setLamp(target:Boolean) {
        val client=current ?: return
        val device=printer
        val requested:Link
        while(true){
            val old=status.value
            val next=old.startLamp(target) ?: return
            if(old.staleBlock(now())!=null){
                (context as PanelApp).notice("打印机状态已过期，请稍后重试")
                return
            }
            if(status.compareAndSet(old,next)){requested=next;break}
        }
        scope.launch(Dispatchers.IO) {
            val claim=checkNotNull(requested.lampRequest)
            if(current!==client || status.value.lampRequest!==claim)return@launch
            // A fast report can arrive before the blocking publish returns.
            val sent=claim.copy(sentAt=now())
            status.update{ if(it.lampRequest===claim)it.copy(lampRequest=sent) else it }
            if(current!==client || status.value.lampRequest!==sent)return@launch
            val ok=runCatching{publish(client,device,"ledctrl",if(target)"on" else "off")}.isSuccess
            if(ok){
                delay(1400)
                if(current!==client || status.value.lampRequest!==sent)return@launch
                runCatching{publish(client,device,"pushall","")}
                delay((sent.sentAt+6000-now()).coerceAtLeast(0L))
            }
            if(current!==client || status.value.lampRequest!==sent)return@launch
            // Keep the target visible and locked during verification. Never retry the write.
            val verifying=sent.copy(verifyAt=now())
            status.update{ if(it.lampRequest===sent)it.copy(lampRequest=verifying) else it }
            while(current===client && status.value.lampRequest===verifying){
                runCatching{publish(client,device,"pushall","")}
                delay(12000)
            }
        }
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
    private val lastAxisQuery=java.util.concurrent.atomic.AtomicLong(-5000L)
    internal fun refreshAxes(){
        val session=current ?: return
        val device=printer
        val last=lastAxisQuery.get()
        val t=now()
        if(!status.value.online || t-last<4000 || !lastAxisQuery.compareAndSet(last,t))return
        scope.launch(Dispatchers.IO){
            if(session===current)runCatching{publish(session,device,"pushall","")}
        }
    }
    private fun verifyFan(session:MqttClient,device:Printer,index:Int,sent:FanRequest){
        scope.launch(Dispatchers.IO){
            delay(1400)
            if(session!==current || status.value.fanRequests[index]!==sent)return@launch
            runCatching{publish(session,device,"pushall","")}
            delay((sent.sentAt+6000-now()).coerceAtLeast(0L))
            val verifying=sent.copy(verifyAt=now())
            status.update{it.setFan(index,sent,verifying)}
            while(session===current && status.value.fanRequests[index]===verifying){
                runCatching{publish(session,device,"pushall","")}
                delay(12000)
            }
        }
    }
    internal val manualUntil=MutableStateFlow(0L)
    private val sending=java.util.concurrent.atomic.AtomicBoolean(false)
    internal suspend fun operate(action:Manual,confirmed:Report) {
        val session=current ?: throw DeviceError("请先连接打印机")
        val device=printer
        val requested=now()
        if(!sending.compareAndSet(false,true))throw DeviceError("上一条指令正在发送")
        val index=(action as? Manual.Fan)?.channel?.minus(1)
        var fan=if(action is Manual.Fan)FanRequest(action.percent) else null
        try {
            // Claim on the UI thread before the sheet clears its slider draft.
            if(index!=null){
                status.update{if(current===session)it.setFan(index,null,fan) else it}
                if(status.value.fanRequests[index]!==fan)throw DeviceError("风速尚未确认")
            }
            withContext(Dispatchers.IO) {
                val link=status.value
                val time=now()
                if(session!==current || !session.isConnected || time-requested>1500 ||
                    !(context as PanelApp).foreground.value || context.black.value)
                    throw DeviceError("连接状态变化，请重新操作")
                if(!device.ready || printer!=device || confirmed.connectionId!=generation ||
                    link.report.connectionId!=generation || confirmed.rack!=link.report.rack ||
                    confirmed.kind!=link.report.kind)throw DeviceError("打印机已变化，请重新确认")
                if(time<manualUntil.value)throw DeviceError("请等待上一次操作完成")
                (link.staleBlock(time) ?: action.blocked(link.report))?.let{throw DeviceError(it)}
                if(confirmed.state!=link.report.state || confirmed.error!=link.report.error)
                    throw DeviceError("打印状态已变化，请重新确认")
                val packet=action.packet(link.report,Commands.next(),confirmedUnloadFault=confirmed.failedUnload)
                if(index!=null){
                    val claim=checkNotNull(fan)
                    val sent=claim.copy(sentAt=now())
                    status.update{it.setFan(index,claim,sent)}
                    fan=sent
                    if(current!==session || status.value.fanRequests[index]!==sent)throw DeviceError("连接状态变化，请重新操作")
                }
                manualUntil.value=time+action.holdMs
                session.publish("device/${device.serial}/request",packet.toByteArray(),0,false)
                if(index!=null)verifyFan(session,device,index,checkNotNull(fan))
                if(action===Manual.Home)scope.launch(Dispatchers.IO){
                    for(wait in listOf(10000L,15000L,5000L)){
                        delay(wait)
                        if(current!==session)return@launch
                        refreshAxes()
                    }
                }
            }
        }catch(e:Exception){
            if(index!=null)status.update{it.setFan(index,fan,null)}
            throw e
        }finally{sending.set(false)}
    }
    private fun retrieveUsage(book:FilamentBook,key:ModelKey,device:Printer){
        val id=book.runId()
        nextAttempt=now()+60_000
        pendingUsage=scope.launch(Dispatchers.IO){
            delay(2200)
            try{
                sourceLock.withLock {
                    if(stock!==book || book.runId()!=id || !book.needsUsage() || printer!=device)return@withLock
                    val card=SdCard(device,tls(device,990))
                    (context as PanelApp).withPlate(card,key){file,plate->
                        attachUsage(book,id,key,measureUsage(file,plate))
                        ModelPreview()
                    }
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){ /* Retry while the same print is active. */ }
        }
    }
    internal fun attachUsage(book:FilamentBook,id:Long,key:ModelKey,usage:List<Portion>){
        synchronized(book){
            val currentReport=status.value.report
            val active=currentReport.modelKey()
            if(book!==stock || book.runId()!=id ||
                active.plate!=null && active.plate!=key.plate ||
                active.name.isNotBlank() && key.name.isNotBlank() && active.name!=key.name)return
            book.attach(id,usage,currentReport)
            status.update{if(stock===book)it.copy(report=book.decorate(it.report)) else it}
        }
    }
    internal fun calibrate(book:FilamentBook?,spool:Spool,value:Stock?){
        if(book==null)throw DeviceError("请先连接打印机")
        synchronized(book){
            val link=status.value
            val live=link.report.slots.find{it.number==spool.number}
            if(stock!==book || !link.online || live?.stockKey!=spool.stockKey || !link.report.hasReel(spool.number))
                throw DeviceError("料卷已变化，请重新选择")
            book.set(live,value)
            status.update{if(stock===book)it.copy(report=book.decorate(it.report)) else it}
        }
    }
    internal suspend fun writeWeight(book:FilamentBook?,spool:Spool,total:Int,left:Int){
        val session=current ?: throw DeviceError("请先连接打印机")
        val device=printer
        if(book==null || !sending.compareAndSet(false,true))throw DeviceError("请等待上一条指令完成")
        try{
            withContext(Dispatchers.IO){
                val link=status.value
                val t=now()
                if(book!==stock || session!==current || !session.isConnected || !(context as PanelApp).visible ||
                    context.black.value || link.controlBlock(t)!=null || t<manualUntil.value)
                    throw DeviceError("请等待设备空闲并确认连接")
                val payload=weightPacket(link.report,spool,total,left,Commands.next())
                manualUntil.value=t+2000
                session.publish("device/${device.serial}/request",payload.toByteArray(),0,false)
                delay(500)
                if(session===current)runCatching{publish(session,device,"pushall","")}
                val answer=withTimeoutOrNull(8000){
                    status.first {v->
                        v.online && v.at>t && v.report.slots.any{it.number==spool.number && it.stockKey==spool.stockKey &&
                            it.capacity==total && it.grams==left}
                    }
                }
                if(answer==null || session!==current)throw DeviceError("未收到设备克数确认，可重新读取或改为本机管理")
                calibrate(book,spool,null)
            }
        }finally{sending.set(false)}
    }
    internal suspend fun <T> withHistory(expected:Printer,block:suspend InternalModels.()->T):T{
        if(printer!=expected || !status.value.online)throw DeviceError("打印机已切换或离线")
        expected.requireCard(current?.isConnected==true)
        return InternalModels.use(expected,tls(expected,6000),block)
    }
    internal fun card():SdCard{
        val p=printer
        p.requireCard(current?.isConnected==true && status.value.online)
        return SdCard(p,tls(p,990))
    }
    internal suspend fun startPrint(plan:PrintPlan,expected:Printer,usage:List<Portion>,original:ReprintKey?=null)=withContext(Dispatchers.IO){
        val session=current ?: throw DeviceError("请先连接打印机")
        if(!expected.canStartFile)throw DeviceError("请先连接打印机")
        if(expected!=printer || !sending.compareAndSet(false,true))throw DeviceError("连接或操作状态变化，请重试")
        try{
            val time=now()
            val rows=if(plan.item.internalStorage)withHistory(expected){list()} else card().list(plan.item.parent)
            val live=rows.singleOrNull{it.path==plan.item.path}
            if(live!=plan.item)throw DeviceError("文件已变化，请刷新后重新选择")
            ensureActive()
            val t=now()
            val link=status.value
            if(session!==current || !session.isConnected || printer!=expected || link.report.kind!=expected.kind || t-time>15000 ||
                !(context as PanelApp).foreground.value || context.black.value)throw DeviceError("确认已失效，请重新检查任务")
            if(t<manualUntil.value)throw DeviceError("请等待上一次操作完成")
            (link.staleBlock(t) ?: plan.blocked(link.report,original))?.let{throw DeviceError(it)}
            val payload=plan.packet(link.report,Commands.next(),original)
            manualUntil.value=t+30000L
            session.publish("device/${expected.serial}/request",payload.toByteArray(),0,false)
            stock?.let{book->synchronized(book){if(printer==expected && session===current)book.planned(plan,usage,t)}}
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
