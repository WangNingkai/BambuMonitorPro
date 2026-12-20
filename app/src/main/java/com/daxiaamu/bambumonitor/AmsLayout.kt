package com.daxiaamu.bambumonitor

import org.json.JSONObject

// A rack is one AMS with one slot per PrintTool. Its identity is independent
// of the command set used by the printer and of the legacy 16-bit tray mask.
enum class Rack(val model:String,val prefix:String,val unit:Int,val title:String,val base:Int,val count:Int) {
    H3C("H3C","32X",32,"AMS 3H",28,9),
    P3C("P3C","331",33,"AMS 3P",37,7);
    // Zero-based slot indices in physical order, looking from the front.
    // The far row is drawn first. Slot keys never depend on display order.
    val rows=listOf((1 until count step 2).toList(),(0 until count step 2).toList())
    companion object {
        fun forUnit(id:Int)=entries.find{it.unit==id}
        fun forSerial(serial:String)=entries.find{serial.startsWith(it.prefix,true)}
        fun forNumber(n:Int)=entries.find{n in it.base until it.base+it.count}
    }
}

internal val Printer.rack get()=Rack.forSerial(serial)
internal val Report.modelTitle get()=rack?.model ?: kind?.title ?: "打印机"
internal val Report.amsTitle get()=rack?.title ?: kind?.amsName ?: "AMS"

// Preserve Studio tray numbers and existing local stock keys. Unknown pairs
// have a separate namespace, never colliding with another unit or 254/255.
internal fun slotNumber(unit:Int,slot:Int):Int {
    if(unit in 0..3 && slot in 0..3)return unit*4+slot
    if(unit==16 && slot in 0..3)return 24+slot
    if(unit in 128..135 && slot==0)return unit
    Rack.forUnit(unit)?.let{if(slot in 0 until it.count)return it.base+slot}
    return 0x10000 + (unit shl 8) + slot
}
internal fun slotUnit(n:Int):Int?=when(n){
    in 0..15 -> n/4
    in 24..27 -> 16
    in 128..135 -> n
    in 0x10000..0x1feff -> (n shr 8) and 255
    else -> Rack.forNumber(n)?.unit
}
internal fun slotIndex(n:Int):Int=when(n){
    in 0..15 -> n%4
    in 24..27 -> n-24
    in 128..135 -> 0
    in 0x10000..0x1feff -> n and 255
    else -> Rack.forNumber(n)?.let{n-it.base} ?: -1
}
internal fun unitName(unit:Int)=when(unit){
    in 0..3 -> ('A'+unit).toString()
    16 -> "AMS Lite"
    in 128..135 -> "HT-"+('A'+(unit-128))
    else -> Rack.forUnit(unit)?.title ?: "AMS $unit"
}
internal fun slotName(n:Int):String {
    val unit=slotUnit(n) ?: return if(n==254)"外置" else "未进料"
    val index=slotIndex(n)+1
    return when{
        unit in 0..3 && index<=4 -> unitName(unit)+index
        unit==16 -> "L$index"
        unit in 128..135 && index==1 -> unitName(unit)
        Rack.forUnit(unit)!=null -> "T$index"
        else -> "$unit-$index"
    }
}

internal fun Report.unitSlots(unit:Int):List<Int> {
    val reported=slots.filter{slotUnit(it.number)==unit}.map{it.number}
    val count=Rack.forUnit(unit)?.count ?: if(unit in 0..3)4 else 0
    return (List(count){slotNumber(unit,it)}+reported).distinct().sortedBy(::slotIndex)
}

// The extruder reports a packed unit/slot pair. tray_now on a rack is
// normally a bare local index. Prefer the pair when both arrive together.
internal fun wireSlot(value:Int):Int {
    if(value !in 0 until 0xff00)return 255
    return slotNumber(value shr 8,value and 255)
}
internal fun Report.reportedTray(p:JSONObject,ams:JSONObject?,layout:Rack?,spools:Collection<Spool>):Int? {
    val ext=p.optJSONObject("device")?.optJSONObject("extruder")
    val heads=ext?.optJSONArray("info").objects()
    val active=(ext?.optInt("state") ?: 0) shr 8 and 1
    val head=heads.firstOrNull{it.optInt("id",0)==active} ?: heads.singleOrNull()
    if(head?.has("snow")==true && (layout!=null || spools.any{it.number !in 0..15})){
        val snow=head.optString("snow").toIntOrNull()
        if(snow!=null)return wireSlot(snow)
    }
    if(ams?.has("tray_now")!=true)return tray
    val raw=ams.optInt("tray_now",255)
    if(raw>255)return wireSlot(raw)
    if(layout!=null && raw in 0 until layout.count)return layout.base+raw
    if(raw in 0..3 && spools.none{it.number==raw} && spools.any{it.number==24+raw})return 24+raw
    if(raw in 0..253 && spools.none{it.number==raw}){
        spools.singleOrNull{slotIndex(it.number)==raw && it.number>255}?.let{return it.number}
    }
    return raw
}
