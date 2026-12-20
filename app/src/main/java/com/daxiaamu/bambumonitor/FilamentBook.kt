package com.daxiaamu.bambumonitor

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

// Filament mass tracks wound cross-sectional area, not outer radius.
internal fun coilRadius(percent:Int):Float {
    val core=.36f
    return kotlin.math.sqrt(core*core+(1f-core*core)*percent.coerceIn(0,100)/100f)
}

internal fun Report.hasReel(n:Int)=if(n in 0..15)trayMask?.let{it and (1 shl n)!=0} ?: present(n)
    else slotUnit(n)!=null && slots.any{it.number==n && (it.type.isNotBlank() || it.rfid || (it.grams?:0)>0 || it.remain>0)}

data class Stock(val total:Int,val left:Double,val estimated:Boolean=false) {
    init{require(total in 1..10000 && left in 0.0..total.toDouble())}
    val percent get()=(left*100/total).roundToInt().coerceIn(0,100)
}
internal val Spool.stockKey get()=if(uid.isNotBlank())"tag-$uid"
    else "slot-$number-${type.uppercase()}-${color.uppercase()}"
internal val Spool.deviceGrams get()=grams?.toDouble() ?: capacity?.let{if(remain in 0..100)it*remain/100.0 else null}
internal val Spool.remainingGrams get()=local?.left ?: deviceGrams
internal val Spool.remainingPercent get()=local?.percent ?: if(grams!=null && capacity!=null)
    (grams*100.0/capacity).roundToInt().coerceIn(0,100) else remain.takeIf{it in 0..100}
internal fun Report.canWriteWeight(s:Spool)=editWeight && (!s.rfid || editRfid) &&
    s.type.isNotBlank() && hasReel(s.number) && slotUnit(s.number)!=null
internal fun weightPacket(r:Report,s:Spool,total:Int,left:Int,sequence:String):String {
    val live=r.slots.single{it.number==s.number}
    require(r.canWriteWeight(live) && live.stockKey==s.stockKey && r.idleBlock==null)
    require(total in 1..10000 && left in 1..total && (!live.rfid || (total==live.capacity && left<=1000)))
    return json("print" to json("command" to "set_filament_weight","sequence_id" to sequence,
        "ams_id" to requireNotNull(slotUnit(s.number)),"slot_id" to slotIndex(s.number),"total" to total,"remain" to left,"src_id" to 1)).toString()
}

// The stock and its consumption watermark are one persisted snapshot per printer.
// No network write is triggered by the estimator.
internal class FilamentBook(raw:String?=null,private val save:(String)->Unit={}){
    private val stocks=mutableMapOf<String,Stock>()
    private var job=""
    private var task=""
    private var inProgress=false
    private var high=0
    private var portions=listOf<Portion>()
    private val charged=mutableMapOf<Int,Int>()
    private val calibrated=mutableMapOf<String,Int>()
    private var observedSlot:Int?=null
    private var mapping=listOf<Int>()
    private var plate:Int?=null
    // Retain only a plan acknowledged by a matching print in this session.
    @Volatile internal var confirmedPlan:PrintPlan?=null
        private set
    private var localPlan:Pair<PrintPlan,List<Portion>>?=null
    private var sent=0L
    private var previous=""
    private var lastName=""
    private var lastNameHash=""
    private var token=0L
    private var ended=false
    private var start:Long?=null
    private var dirty=false
    init{
        if(raw!=null)runCatching {
            val o=JSONObject(raw)
            o.optJSONArray("stocks").objects().forEach{
                stocks[it.getString("key")]=Stock(it.getInt("total"),it.getDouble("left"),it.optBoolean("estimate"))
                calibrated[it.getString("key")]=it.optInt("baseline")
            }
            inProgress=o.optBoolean("running")
            start=o.optLong("start").takeIf{it>0}
            high=o.optInt("percent").coerceIn(0,100)
            job=o.optString("job")
            task=o.optString("task")
            plate=o.optInt("plate",-1).takeIf{it>=0}
            observedSlot=o.optInt("slot",-1).takeIf{slotUnit(it)!=null}
            mapping=o.optJSONArray("map")?.let{a->List(a.length()){a.optInt(it,-1)}}.orEmpty()
            portions=o.optJSONArray("bill").objects().map{item->
                Portion.read(item).also{charged[it.id]=item.optInt("paid")}
            }
        }.onFailure{stocks.clear();reset()}
    }
    private fun reset(){
        confirmedPlan=null
        job="";task="";high=0;portions=emptyList();observedSlot=null;mapping=emptyList();plate=null;start=null
        charged.clear();calibrated.clear();token++;dirty=true;ended=false
    }
    private fun persist(){
        if(!dirty)return
        save(json("stocks" to JSONArray(stocks.map{(k,v)->json("key" to k,"total" to v.total,"left" to v.left,
            "estimate" to v.estimated,"baseline" to calibrated[k])}),
            "job" to job,"task" to task,"running" to inProgress,"plate" to plate,"start" to start,
            "percent" to high,"slot" to observedSlot,"map" to JSONArray(mapping),
            "bill" to JSONArray(portions.map{it.encode().put("paid",charged[it.id]?:0)})).toString())
        dirty=false
    }
    fun set(s:Spool,value:Stock?){
        if(value==null){stocks.remove(s.stockKey);calibrated.remove(s.stockKey)}
        else{
            stocks[s.stockKey]=value
            calibrated[s.stockKey]=if(inProgress || ended)high else 0
        }
        dirty=true;persist()
    }
    private fun slotFor(part:Portion)=part.slot ?: mapping.getOrNull(part.id-1)
        ?: if(portions.size==1)observedSlot else null
    fun decorate(r:Report):Report {
        val spools=r.slots.map{s->s.copy(local=stocks[s.stockKey])}
        val note=when{
            !r.printing || spools.none{it.local!=null} -> ""
            portions.isEmpty() -> "等待切片用量 · 尚未扣料"
            portions.any{slotFor(it)==null} -> "料槽映射不完整 · 未知料槽不扣料"
            portions.all{slotFor(it)?.let(::slotUnit)==null} -> "当前任务未使用 AMS"
            else -> "本机按打印进度估算余量"
        }
        return r.copy(slots=spools,usageNote=note)
    }
    fun planned(plan:PrintPlan,usage:List<Portion>,at:Long) {
        localPlan=plan.copy(plate=plan.plate.copy(thumb=null)) to usage
        sent=at
    }
    @Synchronized fun needsUsage()=portions.isEmpty() && inProgress && stocks.isNotEmpty() && job.isNotBlank()
    @Synchronized fun runId()=token
    fun attach(id:Long,bill:List<Portion>,r:Report){
        if(token!=id || (!inProgress && !ended) || portions.isNotEmpty() || bill.isEmpty())return
        portions=bill;dirty=true
        applyUsage(r)
        persist()
    }
    private fun applyUsage(r:Report){
        if(high==0)return
        for(part in portions){
            val slot=slotFor(part) ?: continue
            if(!r.hasReel(slot) || r.slots.none{it.number==slot})continue
            val s=r.slots.first{it.number==slot}
            val key=s.stockKey
            val stock=stocks[key]
            val from=maxOf(charged[part.id]?:0,calibrated[key]?:0)
            if(high<=from)continue
            if(stock!=null){
                val used=(part.used(high)-part.used(from)).coerceAtLeast(0.0)
                if(used>0)stocks[key]=stock.copy(left=(stock.left-used).coerceAtLeast(0.0),estimated=true)
            }
            charged[part.id]=high
            dirty=true
        }
    }
    fun observe(r:Report,at:Long){
        // An explicitly removed untagged spool has no stable identity to carry over.
        if(stocks.isNotEmpty()) for(s in r.slots){
            val prefix="slot-${s.number}-"
            if(stocks.keys.removeAll{it.startsWith(prefix) && (!r.hasReel(s.number) || it!=s.stockKey)})dirty=true
        }
        if(localPlan!=null && at-sent>120000)localPlan=null
        val active=r.printing
        val finish=r.state=="FINISH"
        if(!active && inProgress && r.taskId.isNotBlank() && r.taskId!="0" &&
            task.isNotEmpty() && fingerprint(r.taskId)!=task){
            reset()
            inProgress=false
        }
        if(active){
            val title=r.name.ifBlank{r.gcodeFile}
            if(title!=lastName){
                lastName=title
                lastNameHash=if(title.isBlank())"" else fingerprint(title)
            }
            val name=lastNameHash
            val id=r.taskId.takeUnless{it=="0" || it.isBlank()}?.let(::fingerprint).orEmpty()
            val different=id.isNotEmpty() && task.isNotEmpty() && id!=task
            val restarted=r.state=="PREPARE" && previous in listOf("RUNNING","PAUSE") && high>0 && r.progress==0
            val changed=previous.isEmpty() && job.isNotEmpty() && name.isNotEmpty() && job!=name
            val freshTime=r.timing.start?.let{time->start?.let{time>it+60_000}}==true
            if(!inProgress || different || restarted || changed || freshTime)reset()
            if(start==null && r.timing.start!=null){start=r.timing.start;dirty=true}
            inProgress=true
            if(name.isNotBlank() && job!=name){job=name;dirty=true}
            if(id.isNotBlank() && task!=id){task=id;dirty=true}
            if(r.mapping.isNotEmpty() && mapping!=r.mapping){mapping=r.mapping;dirty=true}
            if(plate==null && r.modelKey().plate!=null){plate=r.modelKey().plate;dirty=true}
            val pending=localPlan
            if(pending!=null && at-sent in 0..120000 && r.modelKey().matches(pending.first.item) &&
                (plate==null || pending.first.plate.number==plate || pending.first.item.raw)){
                val plan=pending.first
                if(!plan.item.raw){
                    mapping=List(plan.plate.slots){i->plan.mapping[i+1]?.number?.takeIf{plan.ams}?:-1}
                    if(!plan.ams && mapping.isEmpty())mapping=listOf(-1)
                }
                confirmedPlan=plan
                portions=pending.second
                localPlan=null
                dirty=true
            }
            if(r.state=="RUNNING" && r.tray!=null && r.hasReel(r.tray) && observedSlot!=r.tray){
                observedSlot=r.tray;dirty=true
            }
        }
        if(inProgress && (active || finish || r.state in listOf("FAILED","IDLE","CANCELLED","CANCELED"))){
            val progress=when{
                finish -> 100
                r.state=="PREPARE" -> 0
                r.progress!=null -> r.progress
                (r.layers?:0)>0 && r.layer!=null -> ((r.layer-1).coerceAtLeast(0)*100L/r.layers!!).toInt()
                else -> high
            }.coerceIn(0,100)
            if(progress>high){high=progress;dirty=true}
            applyUsage(r)
            if(!active){inProgress=false;ended=true;dirty=true}
        }
        if(ended && !active && r.state.isNotBlank())applyUsage(r)
        if(r.state.isNotBlank())previous=r.state
        persist()
    }
}
