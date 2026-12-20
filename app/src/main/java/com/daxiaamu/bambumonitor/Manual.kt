package com.daxiaamu.bambumonitor

import kotlin.math.abs

// Extended local keys are for display and inventory only. Never put one
// in a motion command in place of a printer's actual tray address.
internal fun Int.hasTrayAddress()=this in 0..15 || this in 24..43 || this in 128..135
internal fun Report.present(slot:Int) = slot.hasTrayAddress() && slots.any{it.number==slot && it.type.isNotBlank()} &&
    (slot !in 0..15 || trayMask?.let{it and (1 shl slot)!=0} != false)
private fun Spool?.loadTemp():Int {
    val a=this?.low ?: return -1
    val b=high ?: return -1
    return if(a<=b)(a+b)/2 else -1
}
internal val Report.filament get()=slots.find{it.number==tray}
internal val Report.minExtrude get()=maxOf(200,filament?.low?:0)
internal val Report.busyAms get()=amsState!=null && (amsState shr 8) !in listOf(0,3)
// A manual stop can leave FAILED with either zero or the cancellation code.
// Keep that task result for history, but use the idle rules for device controls.
private fun Report.manualGuard(allowUnloadRecovery:Boolean=false):String?=when {
    state!="IDLE" && state!="FINISH" && !stopped->"仅空闲或完成后可操作"
    hasPrintFault && !(allowUnloadRecovery && failedUnload)->"请先处理打印机报错"
    failedUnload && amsState==null->"等待 AMS 状态"
    busyAms->if(amsState?.shr(8)==1)"AMS 正在换料" else "AMS 忙，请稍候"
    else->null
}
internal val Report.manualBlock get()=manualGuard()
internal val Report.recoveryBlock get()=manualGuard(allowUnloadRecovery=true)
// File-browser starts and spool writes still require an explicit idle/finish report.
internal val Report.idleBlock get()=if(state=="IDLE" || state=="FINISH")manualBlock else "仅空闲或完成后可操作"
internal val Report.changeBlock:String? get()=when {
    failedUnload -> "AMS 退料故障，请先在打印机上处理"
    else -> manualBlock ?: when {
        amsState==null || tray==null -> "等待 AMS 状态"
        !tray.hasTrayAddress() && tray!=255 -> "请先检查外置料架"
        else -> null
    }
}

// Bambu Studio DevAxis treats a zero *whole field* differently from zero XYZ bits.
// Keep manual confirmation for firmware with no per-axis information.
internal val Report.noAxisFeedback get()=homeFlag==0L && homeBits==0
internal val Report.axisStatus:String get(){
    val bits=homeBits ?: return "未收到回零状态"
    if(noAxisFeedback)return "点动前请确认已回零"
    if(bits==7)return "XYZ 已回零"
    val missing="XYZ".filterIndexed{i,_->bits and (1 shl i)==0}
    return "$missing 未回零"
}

internal sealed class Manual(val label:String,val holdMs:Long=1500) {
    class Move(val axis:Char,val step:Int,val confirmedHome:Boolean=false):Manual(
        (when(axis){'Z'->if(step<0)"热床上升" else "热床下降";else->"$axis"+if(step>0)"+" else "−"})+" ${distance(abs(step))} mm",950) {
        init { require(axis in "XYZ" && abs(step) in listOf(1,10,100)) }
    }
    object Home:Manual("全部回零",30000)
    class Feed(val length:Int,val slot:Int?):Manual((if(length>0)"挤出" else "回抽")+" ${abs(length)} mm",3500){
        init{require(abs(length) in listOf(1,5,10))}
    }
    class Heat(val bed:Boolean,val target:Int):Manual((if(bed)"热床" else "喷嘴")+if(target==0)"停止加热" else "设为 $target°C"){
        init{require(target==0 || target in (if(bed)30..100 else 170..280))}
    }
    class Fan(val channel:Int,val percent:Int):Manual("${listOf("部件","辅助","机箱").getOrNull(channel-1)}风扇 $percent%",900){
        init{require(channel in 1..3 && percent in 0..100)}
    }
    class Change(val from:Int?,val to:Int,val type:String,val color:String):Manual(
        if(to==255)"${slotName(from?:255)} 退料" else "${slotName(to)} 进料",15000) {
        init{ require(to==255 || to.hasTrayAddress()) }
    }
    fun labelFor(kind:PrinterKind?):String {
        if(this !is Move || axis!='Z' || kind?.aSeries!=true)return label
        return (if(step>0)"喷头上升" else "喷头下降")+" ${distance(abs(step))} mm"
    }
    val confirmLabel:String get()=when(this){
        is Move -> if(confirmedHome)"已回零，确认移动" else "确认执行"
        is Change -> if(to==255)"确认退料" else "确认进料"
        else -> "确认执行"
    }
    fun blocked(r:Report):String? {
        val kind=r.kind
        if(kind!=null){
            if(this is Heat && bed && target>kind.bedLimit)return "${kind.title} 热床最高 ${kind.bedLimit}°C"
            if(this is Fan && channel>kind.fanCount)return "${kind.title} 没有此风扇"
        }
        val tuning=this is Fan || this is Heat && bed
        if(tuning && r.state in listOf("PAUSE","RUNNING")){
            if(r.error!=0L || r.busyAms)return "打印机忙碌或报错"
            if(this is Heat && target==0)return "打印中不能关闭热床"
        }else if(this is Change){
            r.changeBlock?.let{return it}
        }else if(this is Move || this===Home || this is Heat && !bed){
            r.recoveryBlock?.let{return it}
        }else r.manualBlock?.let { return it }
        return when(this){
            is Move -> when{
                r.noAxisFeedback && confirmedHome -> null
                r.homeBits==null || r.noAxisFeedback -> r.axisStatus
                r.homeBits and (1 shl "XYZ".indexOf(axis))==0 -> "$axis 轴未回零，请先回零"
                else -> null
            }
            is Feed -> when {
                slot!=r.tray->"料槽已变化，请重新确认"
                r.nozzle==null || r.nozzle<r.minExtrude->"喷嘴需达到 ${r.minExtrude}°C"
                r.nozzle>minOf(280,r.filament?.high?:280)->"喷嘴温度过高"
                else->null
            }
            is Change -> {
                val s=r.slots.find{it.number==if(to==255)from else to}
                when{
                    r.tray!=from -> "当前料槽已变化"
                    to==255 && from==255->"当前没有已装载的耗材"
                    to==from->"该料槽已装载"
                    to==255 && from?.hasTrayAddress()!=true -> "请确认当前料槽"
                    Rack.forNumber(if(to==255)from?:255 else to)?.let{it!=r.rack}==true -> "料箱已变化"
                    to!=255 && !r.present(to)->"料槽为空或未识别"
                    s?.type.orEmpty()!=type || s?.color.orEmpty()!=color->"耗材已变化，请重新选择"
                    else->null
                }
            }
            else ->null
        }
    }
    fun packet(r:Report,sequence:String,confirmedUnloadFault:Boolean=false):String {
        check(blocked(r)==null)
        check(!r.failedUnload || confirmedUnloadFault)
        val p=json("sequence_id" to sequence)
        if(this is Change){
            val unload=to==255
            val n=if(unload)requireNotNull(from) else to
            val unit=requireNotNull(slotUnit(n))
            val index=slotIndex(n)
            val rack=Rack.forNumber(n)!=null
            p.put("command","ams_change_filament").put("ams_id",unit)
                .put("target",when{unload->255;unit>=16->unit;else->to})
                .put("slot_id",when{!unload->index;rack->255-index;else->255})
                .put("curr_temp",if(unload && !rack)210 else r.filament.loadTemp())
                .put("tar_temp",if(unload && !rack)210 else r.slots.find{it.number==n}.loadTemp())
            if(rack)p.put("extruder_id",0)
        }else{
            val code=when(this){
                is Fan -> "M106 P$channel S${(percent*255+50)/100}\n"
                Home -> "G28\n"
                is Move -> "M211 S\nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91\n"+
                    "G1 $axis${distance(step)} F${if(axis=='Z')480 else 1800}\nM1002 pop_ref_mode\nM211 R\n"
                is Feed -> "M1002 push_ref_mode\nM83\nG1 E$length F180\nM1002 pop_ref_mode\n"
                is Heat -> (if(bed)"M140" else "M104")+" S$target\n"
                else -> error("未知操作")
            }
            p.put("command","gcode_line").put("param",code)
        }
        return json("print" to p).toString()
    }
    private companion object {
        fun distance(step:Int)=when(step){1->"0.1";-1->"-0.1";else->(step/10).toString()}
    }
}

internal fun Report.change(target:Int):Manual.Change {
    val s=if(target==255)filament else slots.find{it.number==target}
    return Manual.Change(tray,target,s?.type.orEmpty(),s?.color.orEmpty())
}
internal const val REPORT_TTL=12_000L
internal fun needsReport(t:Long,last:Long,asked:Long):Boolean =
    asked==0L || t-asked>=120_000L || t-maxOf(last,asked)>=7000L

internal fun Link.controlBlock(t:Long):String?=staleBlock(t) ?: report.idleBlock
internal fun Link.staleBlock(t:Long):String?=when{
    !online -> "等待打印机连接"
    // The UI's periodic tick may precede a freshly delivered report. Both use
    // elapsedRealtime, so a newer report has age zero, never a timeout.
    (t-at).coerceAtLeast(0L)>REPORT_TTL -> "状态已过期，等待刷新"
    else -> null
}
