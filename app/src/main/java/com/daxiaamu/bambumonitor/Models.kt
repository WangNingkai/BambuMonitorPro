package com.daxiaamu.bambumonitor

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

fun json(vararg pairs: Pair<String,Any?>) = JSONObject().apply { pairs.forEach { put(it.first,it.second) } }
fun JSONArray?.objects() = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }
fun privateIp(ip: String): Boolean {
    val v = ip.split('.').map { if (!it.matches(Regex("0|[1-9][0-9]{0,2}"))) return false else it.toInt() }
    return v.size == 4 && v.all { it in 0..255 } && (v[0]==10 || v[0]==192 && v[1]==168 || v[0]==172 && v[1] in 16..31)
}
// Model profiles describe hardware differences. Pairing and the printer's
// actual services determine access, including on newly released models.
enum class PrinterKind(val title:String,val prefix:String,val modelId:String) {
    P1S("P1S","01P","C12"), A1("A1","039","N2S"), A1_MINI("A1 mini","030","N1");

    val aSeries get()=this==A1 || this==A1_MINI
    val bedLimit get()=if(this==A1_MINI)80 else 100
    val fanCount get()=if(aSeries)1 else 3
    val amsName get()=if(aSeries)"AMS Lite" else "AMS"
    fun zStep(up:Boolean,amount:Int)=if(up==aSeries)amount else -amount

    companion object {
        fun fromSerial(serial:String)=entries.firstOrNull{serial.startsWith(it.prefix,true)}
        fun advertised(model:String,sn:String)=if(model.isBlank())fromSerial(sn)
            else entries.firstOrNull{model.equals(it.modelId,true) || model.equals(it.title.replace(" ",""),true)}
    }
}

data class Printer(val ip:String="", val serial:String="", val code:String="") {
    internal val kind get()=PrinterKind.fromSerial(serial)
    internal val canStartFile get()=ready
    internal fun requireCard(connected:Boolean){
        if(!connected || !ready)throw DeviceError("请先连接打印机")
    }
    val canIdentify get() = privateIp(ip) && code.matches(Regex("[A-Za-z0-9]{8}"))
    val ready get() = canIdentify && serial.matches(Regex("[A-Za-z0-9]{8,24}"))
    fun select(found:FoundPrinter) = Printer(found.ip,found.sn,if(ip==found.ip && serial==found.sn)code else "")
    suspend fun resolveSerial(read:suspend (String)->String):Printer {
        require(canIdentify)
        if(ready)return this
        return copy(serial=read(ip)).also { check(it.ready) }
    }
}
enum class Route(val label:String) { MI("米家云端"), LAN("米家局域网"), HA("Home Assistant") }
enum class Rule(val label:String) { MANUAL("手动"), PERSON("人体联动"), AMS("耗材联动") }
data class Device(
    val key:String=UUID.randomUUID().toString(), val name:String="", val route:Route=Route.LAN,
    val id:String="", val model:String="", val token:String="", val si:Int=2, val pi:Int=1,
    val rule:Rule=Rule.MANUAL, val materials:String="", val delayMin:Int=0
) {
    internal val meter get()=if(route==Route.MI)hygrometers[model.lowercase()] else null
    val isMeter get()=route==Route.MI && (meter!=null || model.contains(".sensor_ht.",true))
    val identity get() = "$route/$id/" + when{
        isMeter -> "climate"
        route==Route.HA -> ""
        else -> "$si/$pi"
    }
    val types get() = materials.uppercase().split(',', '，','、','\n').map { it.trim() }.filter { it.isNotEmpty() }
    // Keep the legacy key so upgrades and rollbacks preserve existing lamp rules.
    fun encode() = json("key" to key,"name" to name,"route" to route.name,"id" to id,"model" to model,
        "token" to token,"si" to si,"pi" to pi,"rule" to (if(rule==Rule.PERSON) "FACE" else rule.name),"types" to materials,"delay" to delayMin)
}
enum class ScreenDelay(val seconds:Int,val label:String) {
    FIVE_SECONDS(5,"5 秒"), THIRTY_SECONDS(30,"30 秒"),
    ONE_MINUTE(60,"1 分钟"), FIVE_MINUTES(300,"5 分钟");

    val millis get()=seconds*1000L
    companion object {
        fun fromSeconds(value:Int)=entries.firstOrNull { it.seconds==value } ?: THIRTY_SECONDS
    }
}

data class Config(val printer:Printer=Printer(), val devices:List<Device> = emptyList(),
    val detect:Boolean=false,val lock:Boolean=false,val mi:String="",val haUrl:String="",val haToken:String="",
    val screenDelay:ScreenDelay=ScreenDelay.THIRTY_SECONDS) {
    fun encode() = json("ip" to printer.ip,"sn" to printer.serial,"code" to printer.code,
        "devices" to JSONArray(devices.map { it.encode() }),"detect" to detect,"lock" to lock,
        "mi" to mi,"ha" to haUrl,"token" to haToken,
        "screen_delay" to screenDelay.seconds).toString()
    companion object {
        fun decode(s:String) = JSONObject(s).run {
            Config(Printer(optString("ip"),optString("sn"),optString("code")),
                optJSONArray("devices").objects().map { d -> d.run {
                    Device(getString("key"),getString("name"),Route.valueOf(getString("route")),getString("id"),
                        optString("model"),optString("token"),optInt("si",2),optInt("pi",1),
                        when(val rule=getString("rule")){ "FACE" -> Rule.PERSON; else -> Rule.valueOf(rule) },optString("types"),optInt("delay"))
                } },optBoolean("detect"),optBoolean("lock"),optString("mi"),optString("ha"),optString("token"),
                ScreenDelay.fromSeconds(optInt("screen_delay")))
        }
    }
}

data class Spool(val number:Int,val type:String="",val color:String="",val remain:Int=-1,val low:Int?=null,val high:Int?=null,
    val capacity:Int?=null,val grams:Int?=null,val uid:String="",val rfid:Boolean=false,val local:Stock?=null,
    val transparent:Boolean=false)

// Keep RGB for existing spool keys and material matching. Only the gauge needs alpha.
private fun String.hasTransparency()=length==8 && all{it.digitToIntOrNull(16)!=null} &&
    !endsWith("FF",ignoreCase=true)
// AMS humidity_raw is relative humidity. The legacy humidity field is a
// five-step index, not a percentage. Each unit can update either field alone.
data class AmsHumidity(val percent:Int?=null,val level:Int?=null){
    val label get()=when{
        percent!=null -> "湿度 $percent%"
        level!=null -> "湿度 $level 级"
        else -> null
    }
    fun merge(unit:JSONObject):AmsHumidity{
        fun read(key:String,old:Int?,range:IntRange)=if(!unit.has(key))old
            else unit.optString(key).trim().toIntOrNull()?.takeIf{it in range}
        return AmsHumidity(read("humidity_raw",percent,1..100),read("humidity",level,1..5))
    }
}

data class Report(
    val state:String="",val name:String="",val progress:Int?=null,val left:Int?=null,
    val layer:Int?=null,val layers:Int?=null,val nozzle:Double?=null,val nozzleTarget:Int?=null,
    val bed:Double?=null,val bedTarget:Int?=null,val light:Boolean?=null,val speed:Int?=null,
    val slots:List<Spool> = emptyList(), val tray:Int?=null,val error:Long=0,val wifi:String="",
    val homeBits:Int?=null,val amsState:Int?=null,val trayMask:Int?=null,
    val fans:List<Int?> = listOf(null,null,null),val timing:PrintTiming=PrintTiming(),
    val gcodeFile:String="",val plateIndex:Int?=null,val taskId:String="",
    val amsHumidity:Map<Int,AmsHumidity> = emptyMap(),
    val editWeight:Boolean=false,val editRfid:Boolean=false,val mapping:List<Int> = emptyList(),
    val usageNote:String="",val homeFlag:Long?=null,
    val chamberTemp:Double?=null,val amsTemps:Map<Int,Double> = emptyMap(),
    val kind:PrinterKind?=null,val rack:Rack?=null,val connectionId:Int=0
) {
    val amsUnits get()=(listOfNotNull(rack?.unit)+slots.mapNotNull{slotUnit(it.number)}+amsHumidity.keys+amsTemps.keys).distinct().ifEmpty{listOf(0)}
    val activeAms get()=tray?.let(::slotUnit) ?: amsUnits.first()
    val current get() = slots.find { it.number==tray }?.type?.trim()?.takeIf { it.isNotBlank() }
    val printing get() = state in setOf("RUNNING","PAUSE","PREPARE")
    // Preserve the cancellation code in task details without treating it as an active fault.
    val stopped get()=state=="FAILED" || state=="CANCELED" || state=="CANCELLED"
    val cancelledTask get()=stopped && error==0x0300400CL
    val failedUnload get()=state=="FAILED" && error==0x07008003L
    val hasPrintFault get()=error!=0L && !cancelledTask
    val status get() = when(state) {
        "RUNNING" -> "打印中"; "PAUSE" -> "已暂停"; "PREPARE" -> "准备中"
        "IDLE" -> "空闲"; "FINISH" -> "已完成"; "FAILED" -> if(cancelledTask)"已取消" else "打印失败"
        "CANCELED","CANCELLED" -> "已取消"
        "" -> "等待状态"; else -> state
    }
    // P1S sends deltas. Missing fields are unchanged, explicitly empty trays clear cached data.
    fun merge(p:JSONObject,fanUpdate:List<Int?> = p.fanReadings(),p1s:Boolean=false):Report {
        fun int(k:String,old:Int?) = if(p.has(k)) p.optInt(k,-1).takeIf { it>=0 } else old
        fun temp(k:String,old:Double?) = if(p.has(k)) p.optDouble(k).takeIf { it.isFinite() && it>=0 } else old
        fun sensor(value:Double?)=value?.takeIf{it in 0.5..120.0}
        val ctc=p.optJSONObject("device")?.optJSONObject("ctc")?.optJSONObject("info")
        val chamber=when{
            kind?.aSeries==true -> null
            // Newer controllers pack target and current into the high and low words.
            ctc?.has("temp")==true -> sensor((ctc.optLong("temp",-1L) and 0xffffL).toDouble())
            // The stock P1S can report a constant 5 despite having no chamber probe.
            p.has("chamber_temper") -> sensor(p.optDouble("chamber_temper"))?.takeUnless{p1s && it==5.0}
            else -> chamberTemp
        }
        val a = p.optJSONObject("ams")
        val spools=slots.associateBy { it.number }.toMutableMap()
        val units=a?.optJSONArray("ams")
        val layout=units.objects().firstNotNullOfOrNull{Rack.forUnit(it.optInt("id",-1))} ?: rack
        val humidity=amsHumidity.toMutableMap()
        val temperatures=amsTemps.toMutableMap()
        if(units?.length()==0){spools.clear();humidity.clear();temperatures.clear()}
        units.objects().forEach { unit ->
            val unitId=unit.optInt("id",if(unit.has("id"))-1 else 0)
            val trays=unit.optJSONArray("tray")
            if(unitId !in 0..254 || (unitId !in 0..3 && unitId !in 128..135 && Rack.forUnit(unitId)==null &&
                trays==null && spools.keys.none{slotUnit(it)==unitId}))return@forEach
            val zone=unit.optJSONArray("zone_info").objects().firstOrNull{it.optInt("zone_id",0)==0}
            if(unit.has("temp") || zone?.has("temp")==true){
                val reading=sensor(if(unit.has("temp"))unit.optDouble("temp") else zone?.optDouble("temp"))
                if(reading==null)temperatures.remove(unitId) else temperatures[unitId]=reading
            }
            if(unit.has("humidity_raw") || unit.has("humidity") || zone!=null){
                val last=humidity[unitId]?:AmsHumidity()
                val reading=(zone?.let{last.merge(it)} ?: last).merge(unit)
                if(reading.percent==null && reading.level==null)humidity.remove(unitId)
                else humidity[unitId]=reading
            }
            if(trays?.length()==0)spools.keys.removeAll{slotUnit(it)==unitId}
            trays.objects().forEach tray@{ t ->
                val slot=t.optInt("id",-1)
                if(slot !in 0..254)return@tray
                val i=slotNumber(unitId,slot)
                val old=spools[i]
                // An empty rack position still carries placeholder color and weight fields.
                // A weight-only delta, in contrast, does not clear a known material.
                val empty=t.length()==1 || (t.has("tray_type") && t.optString("tray_type").isBlank() &&
                    (i !in 0..15 || !t.has("remain_g")))
                fun tag(k:String)=t.optString(k).trim().takeIf{it.length in 1..80 && it.any{ch->ch!='0'} && it.all{ch->ch.isLetterOrDigit() || ch=='-'}}
                val uid=tag("tag_uid") ?: tag("tray_uuid") ?: if(t.has("tag_uid") || t.has("tray_uuid"))"" else old?.uid.orEmpty()
                val keep=old?.takeIf{uid==it.uid && t.optString("tray_type",it.type)==it.type &&
                    t.optString("tray_color",it.color).take(6).equals(it.color,true)}
                // The AMS 3P can send zero grams even while feeding PETG. Prefer a
                // positive percentage, otherwise leave a loaded rack spool unmeasured.
                val rackSlot=Rack.forUnit(unitId)!=null
                val resetWeight=rackSlot && t.optInt("remain_g",-1)==0
                val percent=t.optInt("remain",if(resetWeight)-1 else keep?.remain?:-1)
                    .takeIf{it in 0..100 && !(rackSlot && it==0)} ?: -1
                val exact=t.optInt("remain_g",if(percent==keep?.remain)keep.grams?:-1 else -1)
                    .takeIf{it in 0..10000 && !(rackSlot && it==0)}
                spools[i]=if(empty) Spool(i) else Spool(i,t.optString("tray_type",old?.type.orEmpty()),
                    t.optString("tray_color",old?.color.orEmpty()).take(6),percent,
                    t.optInt("nozzle_temp_min",keep?.low?:0).takeIf{it in 150..300},
                    t.optInt("nozzle_temp_max",keep?.high?:0).takeIf{it in 150..300},
                    t.optInt("tray_weight",keep?.capacity?:0).takeIf{it in 1..10000},exact,uid,
                    if(t.has("tag_uid"))tag("tag_uid")!=null else keep?.rfid==true,
                    transparent=if(t.has("tray_color"))t.optString("tray_color").hasTransparency()
                        else keep?.transparent==true)
            }
        }
        a?.optString("ams_exist_bits")?.removePrefix("0x")?.toLongOrNull(16)?.let{mask->
            fun removed(id:Int)=id in 0..3 && mask and (1L shl id)==0L
            humidity.keys.removeAll(::removed)
            temperatures.keys.removeAll(::removed)
            spools.keys.removeAll{removed(slotUnit(it) ?: -1)}
        }
        val next=p.optString("gcode_state",state)
        val id=p.optString("subtask_id").takeUnless{it=="" || it=="0"} ?: p.optString("task_id")
        val fresh=(!printing && state.isNotEmpty() && next in setOf("PREPARE","RUNNING","PAUSE")) ||
            (id.isNotEmpty() && id!="0" && taskId.isNotEmpty() && taskId!="0" && taskId!=id)
        val maps=p.optJSONArray("ams_mapping") ?: a?.optJSONArray("ams_mapping")
        val packed=p.optJSONArray("mapping")
        val ids=when{
            packed!=null && (layout!=null || spools.keys.any{it>15}) ->
                List(packed.length().coerceAtMost(64)){wireSlot(packed.optInt(it,-1))}
            maps!=null -> List(maps.length().coerceAtMost(64)){maps.optInt(it,-1)}
            fresh -> emptyList()
            else -> mapping
        }
        fun feature(name:String,old:Boolean)=when(p.optString(name).lowercase()){
            "1","true"->true
            "0","false"->false
            else->old
        }
        val file=p.optString("gcode_file",if(fresh)"" else gcodeFile)
        val title=p.optString("subtask_name",if(fresh)"" else name).ifBlank{file}
        val flag=if(p.has("home_flag"))p.optString("home_flag").trim().let { raw ->
            val number=if(raw.startsWith("0x",true))raw.drop(2).toLongOrNull(16) else raw.toLongOrNull()
            number?.takeIf{it in Int.MIN_VALUE.toLong()..0xffff_fffeL && it != -1L}?.and(0xffff_ffffL)
        } else homeFlag
        return Report(next,title,
            int("mc_percent",if(fresh)null else progress)?.takeIf{it in 0..100},int("mc_remaining_time",left),int("layer_num",if(fresh)null else layer),
            int("total_layer_num",if(fresh)null else layers),temp("nozzle_temper",nozzle),int("nozzle_target_temper",nozzleTarget),
            temp("bed_temper",bed),int("bed_target_temper",bedTarget),
            p.chamberLight() ?: light,int("spd_lvl",speed),
            spools.values.sortedBy{it.number},reportedTray(p,a,layout,spools.values),
            p.optLong("print_error",error),p.optString("wifi_signal",wifi),
            if(p.has("home_flag"))flag?.toInt()?.and(7) else homeBits,
            int("ams_status",amsState),
            if(a?.has("tray_exist_bits")==true)a.optString("tray_exist_bits").removePrefix("0x").toLongOrNull(16)?.toInt() else trayMask,
            fans.mapIndexed { i,old->fanUpdate[i]?:old },timing,file,int("plate_idx",if(fresh)null else plateIndex)?.takeIf{it in 1..999},
            id.ifBlank{if(fresh)"" else taskId},amsHumidity=humidity,
            editWeight=feature("support_filament_remain_edit",editWeight),
            editRfid=feature("support_filament_remain_edit_rfid",editRfid),mapping=ids,homeFlag=flag,
            chamberTemp=chamber,amsTemps=temperatures,kind=kind,rack=layout,connectionId=connectionId)
    }
}

private val fanKeys=listOf("cooling_fan_speed","big_fan1_speed","big_fan2_speed")
// Packed PWM uses one byte per fan. Older reports send individual 0..15 levels.
internal fun JSONObject.fanReadings():List<Int?> {
    val gear=optLong("fan_gear",-1L).takeIf{it in 0..0xffff_ffffL}
    return fanKeys.mapIndexed { i,key->
        if(gear!=null)(((gear shr (8*i)).toInt() and 255)*100+127)/255
        else optInt(key,-1).takeIf{it in 0..15}?.let{(it*100+7)/15}
    }
}

internal fun JSONObject.chamberLight():Boolean? = when(
    optJSONArray("lights_report").objects().firstOrNull{it.optString("node")=="chamber_light"}?.optString("mode")
){
    "on" -> true
    "off" -> false
    else -> null
}

class PresenceTimer(private var last:Long) {
    private var person:Boolean? = null
    // Touch extends screen time only. The person automation keeps its 30-second delay.
    fun screenDue(now:Long,touched:Long,delay:ScreenDelay)=now-maxOf(last,touched)>=delay.millis

    fun frame(now:Long,found:Boolean):Boolean? {
        if(found) { last=now; person=true }
        else if(now-last>=30_000) person=false
        return person
    }
}

// Returns null while the source is unreliable or the rule has no instruction.
// Never turns off a fan just because the application started with an idle printer.
class Automation {
    var until:Long?=null
        private set
    private var active=false
    fun decide(d:Device,now:Long,person:Boolean?,report:Report?):Boolean? {
        if(d.isMeter)return null
        if(d.rule==Rule.PERSON) return person
        if(d.rule!=Rule.AMS || report==null || d.types.isEmpty()) return null
        if(report.printing) {
            until=null
            if(report.state=="PREPARE") return null
            val type=report.current ?: return null
            active=true
            return type.uppercase() in d.types
        }
        if(report.state !in listOf("FINISH","IDLE","FAILED") || !active) return null
        if(until==null) until=now+d.delayMin*60000L
        return if(now>=until!!) false else null
    }
}
