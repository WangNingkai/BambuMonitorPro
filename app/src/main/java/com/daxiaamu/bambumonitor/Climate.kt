package com.daxiaamu.bambumonitor

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class Climate(val temperature:Double?=null,val humidity:Double?=null,
                   val reported:Long?=null,val readAt:Long=System.currentTimeMillis(),val issue:String=""){
    val available get()=temperature!=null || humidity!=null
    val tempText get()=temperature?.let{String.format(Locale.ROOT,"%.1f",it)} ?: "—"
    val rhText get()=humidity?.let{String.format(Locale.ROOT,"%.1f",it).removeSuffix(".0")} ?: "—"
    val compact get()="$tempText°C   $rhText%"
    val timeLabel get():String {
        val pattern=if(reported!=null)"MM-dd HH:mm" else "HH:mm"
        val time=Instant.ofEpochMilli(reported ?: readAt).atZone(ZoneId.systemDefault())
        return (if(reported!=null)"上报 " else "读取 ")+time.format(DateTimeFormatter.ofPattern(pattern))
    }
}

private fun JSONObject.reportedAt():Long?{
    for(key in listOf("updateTime","update_time","timestamp","time")){
        val raw=optLong(key,0)
        val ms=if(raw in 1..9_999_999_999L)raw*1000 else raw
        if(ms in 946684800000L..System.currentTimeMillis()+300000L)return ms
    }
    return null
}

private fun parseClimate(d:Device,rows:List<JSONObject>):Climate{
    val spec=requireNotNull(d.meter)
    val same=rows.filter{it.optString("did")==d.id && it.optInt("siid")==spec.service}
    fun measure(id:Int,range:ClosedFloatingPointRange<Double>):Pair<Double,Long?>?{
        val row=same.singleOrNull{it.optInt("piid")==id && it.optInt("code",-1)==0} ?: return null
        val value=row.opt("value")?.toString()?.toDoubleOrNull()?.takeIf{it.isFinite() && it in range} ?: return null
        return value to row.reportedAt()
    }
    val t=measure(spec.temperature,-100.0..150.0)
    val h=measure(spec.humidity,0.0..100.0)
    val problem=when{
        t==null && h==null -> "暂无数据，请检查米家或蓝牙网关"
        t==null -> "温度未上报"
        h==null -> "湿度未上报"
        else -> ""
    }
    return Climate(t?.first,h?.first,listOfNotNull(t?.second,h?.second).minOrNull(),issue=problem)
}

// BLE devices may only report through a gateway. Ask for the latest cloud values
// together, without waking or sending commands to individual devices.
internal fun readClimates(devices:List<Device>,get:(JSONObject)->JSONArray):Map<String,Climate>{
    val output=mutableMapOf<String,Climate>()
    val meters=devices.filter{it.isMeter}.distinctBy{it.id}
    for(d in meters)if(d.meter==null)output[d.key]=Climate(issue="该型号暂无温湿度规格")
    for(group in meters.filter{it.meter!=null}.chunked(8)){
        val params=JSONArray()
        for(d in group){
            val spec=requireNotNull(d.meter)
            for(pi in listOf(spec.temperature,spec.humidity)){
                params.put(json("did" to d.id,"siid" to spec.service,"piid" to pi))
            }
        }
        val rows=try{get(json("params" to params,"datasource" to 1)).objects()}
        catch(e:java.util.concurrent.CancellationException){throw e}
        catch(e:Exception){
            for(d in group)output[d.key]=Climate(issue=e.explain())
            continue
        }
        for(d in group)output[d.key]=parseClimate(d,rows)
    }
    return output
}
