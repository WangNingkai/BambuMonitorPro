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
data class Printer(val ip:String="", val serial:String="", val code:String="") {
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
enum class Rule(val label:String) { MANUAL("手动"), FACE("人脸联动"), AMS("耗材联动") }
data class Device(
    val key:String=UUID.randomUUID().toString(), val name:String="", val route:Route=Route.LAN,
    val id:String="", val model:String="", val token:String="", val si:Int=2, val pi:Int=1,
    val rule:Rule=Rule.MANUAL, val materials:String="", val delayMin:Int=0
) {
    val identity get() = "$route/$id/" + if(route==Route.HA) "" else "$si/$pi"
    val types get() = materials.uppercase().split(',', '，','、','\n').map { it.trim() }.filter { it.isNotEmpty() }
    fun encode() = json("key" to key,"name" to name,"route" to route.name,"id" to id,"model" to model,
        "token" to token,"si" to si,"pi" to pi,"rule" to rule.name,"types" to materials,"delay" to delayMin)
}
data class Config(val printer:Printer=Printer(), val devices:List<Device> = emptyList(),
    val detect:Boolean=false,val lock:Boolean=false,val mi:String="",val haUrl:String="",val haToken:String="") {
    fun encode() = json("ip" to printer.ip,"sn" to printer.serial,"code" to printer.code,
        "devices" to JSONArray(devices.map { it.encode() }),"detect" to detect,"lock" to lock,
        "mi" to mi,"ha" to haUrl,"token" to haToken).toString()
    companion object {
        fun decode(s:String) = JSONObject(s).run {
            Config(Printer(optString("ip"),optString("sn"),optString("code")),
                optJSONArray("devices").objects().map { d -> d.run {
                    Device(getString("key"),getString("name"),Route.valueOf(getString("route")),getString("id"),
                        optString("model"),optString("token"),optInt("si",2),optInt("pi",1),
                        Rule.valueOf(getString("rule")),optString("types"),optInt("delay"))
                } },optBoolean("detect"),optBoolean("lock"),optString("mi"),optString("ha"),optString("token"))
        }
    }
}

data class Spool(val number:Int,val type:String="",val color:String="",val remain:Int=-1,val low:Int?=null,val high:Int?=null)
data class Report(
    val state:String="",val name:String="",val progress:Int?=null,val left:Int?=null,
    val layer:Int?=null,val layers:Int?=null,val nozzle:Double?=null,val nozzleTarget:Int?=null,
    val bed:Double?=null,val bedTarget:Int?=null,val light:Boolean?=null,val speed:Int?=null,
    val slots:List<Spool> = emptyList(), val tray:Int?=null,val error:Long=0,val wifi:String="",
    val homeBits:Int?=null,val amsState:Int?=null,val trayMask:Int?=null,
    val fans:List<Int?> = listOf(null,null,null)
) {
    val current get() = slots.find { it.number==tray }?.type?.trim()?.takeIf { it.isNotBlank() }
    val printing get() = state in setOf("RUNNING","PAUSE","PREPARE")
    val status get() = when(state) {
        "RUNNING" -> "打印中"; "PAUSE" -> "已暂停"; "PREPARE" -> "准备中"
        "IDLE" -> "空闲"; "FINISH" -> "已完成"; "FAILED" -> "打印失败"
        "" -> "等待状态"; else -> state
    }
    // P1S sends deltas. Missing fields are unchanged, explicitly empty trays clear cached data.
    fun merge(p:JSONObject):Report {
        fun int(k:String,old:Int?) = if(p.has(k)) p.optInt(k,-1).takeIf { it>=0 } else old
        fun temp(k:String,old:Double?) = if(p.has(k)) p.optDouble(k).takeIf { it.isFinite() && it>=0 } else old
        val a = p.optJSONObject("ams")
        val spools=slots.associateBy { it.number }.toMutableMap()
        val units=a?.optJSONArray("ams")
        if(units?.length()==0) spools.clear()
        units.objects().forEach { unit ->
            val base=unit.optInt("id",0)*4
            if(unit.optJSONArray("tray")?.length()==0) repeat(4){spools.remove(base+it)}
            unit.optJSONArray("tray").objects().forEach { t ->
                val i=base+t.getInt("id")
                val old=spools[i]
                val empty=t.length()==1 || t.has("tray_type") && t.optString("tray_type").isBlank()
                val keep=old?.takeIf{!t.has("tray_type") || t.optString("tray_type")==it.type}
                spools[i]=if(empty) Spool(i) else Spool(i,t.optString("tray_type",old?.type.orEmpty()),
                    t.optString("tray_color",old?.color.orEmpty()).take(6),t.optInt("remain",keep?.remain?:-1),
                    t.optInt("nozzle_temp_min",keep?.low?:0).takeIf{it in 150..300},
                    t.optInt("nozzle_temp_max",keep?.high?:0).takeIf{it in 150..300})
            }
        }
        val lamp=p.optJSONArray("lights_report").objects().find{ it.optString("node")=="chamber_light" }
        return Report(p.optString("gcode_state",state),p.optString("subtask_name",p.optString("gcode_file",name)),
            int("mc_percent",progress)?.coerceAtMost(100),int("mc_remaining_time",left),int("layer_num",layer),
            int("total_layer_num",layers),temp("nozzle_temper",nozzle),int("nozzle_target_temper",nozzleTarget),
            temp("bed_temper",bed),int("bed_target_temper",bedTarget),
            when(lamp?.optString("mode")){"on"->true;"off"->false;else->light},int("spd_lvl",speed),
            spools.values.sortedBy{it.number},if(a?.has("tray_now")==true) a.optInt("tray_now",255) else tray,
            p.optLong("print_error",error),p.optString("wifi_signal",wifi),
            if(p.has("home_flag"))p.optLong("home_flag",-1L).takeIf{it>=0}?.toInt()?.and(7) else homeBits,
            int("ams_status",amsState),
            if(a?.has("tray_exist_bits")==true)a.optString("tray_exist_bits").removePrefix("0x").toLongOrNull(16)?.toInt() else trayMask,
            listOf("cooling_fan_speed","big_fan1_speed","big_fan2_speed").mapIndexed { i,key->
                if(!p.has(key))fans[i] else p.optInt(key,-1).takeIf{it in 0..15}?.let{(it*100+7)/15}
            })
    }
}

class PresenceTimer(private var last:Long) {
    var face:Boolean? = null
        private set
    fun frame(now:Long,found:Boolean):Boolean? {
        if(found) { last=now; face=true }
        else if(now-last>=30_000) face=false
        return face
    }
}

// Returns null while the source is unreliable or the rule has no instruction.
// Never turns off a fan just because the application started with an idle printer.
class Automation {
    var until:Long?=null
        private set
    private var active=false
    fun decide(d:Device,now:Long,person:Boolean?,report:Report?):Boolean? {
        if(d.rule==Rule.FACE) return person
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
