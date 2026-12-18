package com.daxiaamu.bambumonitor

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

// A curve contains cumulative fractions in ten-thousandths, indexed by M73 progress.
internal data class Portion(val id:Int,val grams:Double,val slot:Int?=null,val curve:List<Int> = emptyList()){
    fun used(percent:Int)=grams*(curve.getOrNull(percent)?.div(10000.0) ?: (percent/100.0))
    fun encode()=json("id" to id,"g" to grams,"slot" to slot,"curve" to JSONArray(curve))
    companion object{
        fun read(o:JSONObject):Portion {
            val points=o.getJSONArray("curve")
            return Portion(o.getInt("id"),o.getDouble("g"),o.optInt("slot",-1).takeIf{it>=0},List(points.length()){points.getInt(it)})
        }
    }
}

internal class UsageScan {
    private val header=mutableMapOf<Int,Double>()
    private val buckets=mutableMapOf<Int,DoubleArray>()
    private val retract=DoubleArray(64)
    private var percent=0
    private var lastMark=-1
    private var ordered=true
    fun comment(text:String){
        if(text.startsWith("filament used [g]") || text.startsWith("filament_used_[g]") ||
            text.startsWith("filament_used_g")){
            text.substringAfter('=',"").split(',').take(64).forEachIndexed{i,g->
                g.trim().toDoubleOrNull()?.takeIf{it>0 && it<=100000}?.let{header[i+1]=it}
            }
        }
    }
    fun mark(p:Int){
        if(p !in 0..100)return
        if(p<lastMark)ordered=false
        percent=p.coerceAtMost(99)
        lastMark=p
    }
    fun extrude(tool:Int,delta:Double){
        if(!delta.isFinite() || delta==0.0 || tool !in 0..63)return
        if(delta<0){retract[tool]-=delta;return}
        val paid=minOf(delta,retract[tool])
        retract[tool]-=paid
        buckets.getOrPut(tool+1){DoubleArray(100)}[percent]+=delta-paid
    }
    fun portions(plate:Plate):List<Portion>{
        val weights=if(plate.materials.isEmpty())header else plate.materials.mapNotNull { m->
            (m.grams ?: header[m.index])?.let{m.index to it}
        }.toMap()
        return weights.map{(id,g)->
            val data=buckets[id]
            val total=data?.sum()?:0.0
            val curve=if(data!=null && total.isFinite() && total>0 && ordered && lastMark>=90 && buckets.values.any{a->a.count{it>0}>=3}){
                var sum=0.0
                List(101){i->
                    if(i>0)sum+=data[i-1]
                    (10000*sum/total).roundToInt().coerceIn(0,10000)
                }
            }else emptyList()
            Portion(id,g,curve=curve)
        }
    }
}

internal suspend fun measureUsage(file:File?,plate:Plate):List<Portion> = withContext(Dispatchers.Default){
    val scan=UsageScan()
    if(file!=null)try{
        val reader=Toolpath(scan)
        val job=coroutineContext[Job]
        if(plate.number==0 && file.length() in 1..PREVIEW_BYTES)
            file.inputStream().use{reader.measure(it,job)}
        else if(plate.number>0)ZipFile(file).use{zip->
            val entry=zip.getEntry(plate.entry)
            if(entry!=null && entry.size in 1..PREVIEW_BYTES)zip.getInputStream(entry).use{reader.measure(it,job)}
        }
    }catch(e:CancellationException){throw e}catch(_:Exception){return@withContext UsageScan().portions(plate)}
    scan.portions(plate)
}
