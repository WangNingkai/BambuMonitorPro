package com.daxiaamu.bambumonitor

import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class PrintTiming(val start:Long?=null,val end:Long?=null) {
    fun duration(until:Long?=end):String? {
        if(start==null || until==null || until<start)return null
        val seconds=(until-start)/1000
        val minutes=seconds/60
        return when {
            minutes>=60 -> "${minutes/60}小时${minutes%60}分"
            minutes>0 -> "${minutes}分${seconds%60}秒"
            else -> "${seconds}秒"
        }
    }
}

internal fun printTime(ms:Long,detail:Boolean=false,zone:ZoneId=ZoneId.systemDefault(),
                       today:LocalDate=LocalDate.now(zone)):String {
    val date=Instant.ofEpochMilli(ms).atZone(zone)
    val pattern=when {
        detail -> "yyyy-MM-dd HH:mm:ss"
        date.toLocalDate()==today -> "HH:mm"
        date.toLocalDate()==today.minusDays(1) -> "'昨天' HH:mm"
        else -> "MM-dd HH:mm"
    }
    return date.format(DateTimeFormatter.ofPattern(pattern))
}

internal fun fingerprint(value:String)=MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString(""){"%02x".format(it)}

private fun JSONObject.stamp(key:String,now:Long):Long? {
    val raw=optLong(key,0L)
    val ms=if(raw in 1..9_999_999_999L)raw*1000 else raw
    return ms.takeIf { it in 1_577_836_800_000L..now }
}

// One record per printer. A fresh MQTT session must identify the job before restoring it.
private data class JobRecord(val name:String="",val id:String="",val timing:PrintTiming=PrintTiming()) {
    fun encode()=json("name" to name,"id" to id,"start" to timing.start,"end" to timing.end).toString()
    companion object {
        fun read(value:String?,now:Long):JobRecord {
            if(value==null)return JobRecord()
            return runCatching {
                val data=JSONObject(value)
                val start=data.stamp("start",now)
                val end=data.stamp("end",now)?.takeIf { start==null || it>=start }
                JobRecord(data.optString("name"),data.optString("id"),PrintTiming(start,end))
            }.getOrDefault(JobRecord())
        }
    }
}

internal class PrintTracker(saved:String?,now:Long,private val save:(String?)->Unit) {
    private var cached=JobRecord.read(saved,now)
    private var job=JobRecord()
    private var restored=false
    private var previous=""
    private var lastName=""
    private var nameKey=""
    private var reportedStart:Long?=null
    private var taskId=""
    private var transition:Long?=null

    fun update(r:Report,delta:JSONObject,at:Long,continuous:Boolean):PrintTiming {
        val starting=r.printing && previous in listOf("IDLE","FINISH","FAILED","SLICING")
        val ending=r.state=="FINISH" && previous in listOf("RUNNING","PREPARE","PAUSE")
        val first=previous.isEmpty()
        previous=r.state
        if(starting || (!r.printing && r.state!="FINISH" && r.state.isNotBlank()))restored=false
        if(starting){
            taskId=""
            reportedStart=null
            transition=at
            job=JobRecord()
        }
        if(lastName!=r.name){
            lastName=r.name
            nameKey=if(r.name.isBlank())"" else fingerprint(r.name)
        }
        val id=delta.optString("subtask_id").toLongOrNull()?.takeIf{it>0}
            ?:delta.optString("task_id").toLongOrNull()?.takeIf{it>0}
        if(id!=null)taskId=fingerprint(id.toString())
        val stamp=delta.stamp("gcode_start_time",at)
        // PREPARE may still carry the last file's timestamp. RUNNING can supply the new one later.
        if(stamp!=null && stamp>=(transition?:0L)-60_000)reportedStart=stamp
        if(r.state.isBlank())return PrintTiming()
        if(!r.printing && r.state!="FINISH"){
            job=JobRecord()
            taskId=""
            reportedStart=null
            transition=null
            remember(job)
            return job.timing
        }
        val old=cached.timing
        val same=when {
            taskId.isNotEmpty() && cached.id.isNotEmpty() && taskId!=cached.id -> false
            reportedStart!=null && old.start!=null -> reportedStart==old.start
            taskId.isNotEmpty() && cached.id.isNotEmpty() -> true
            else -> nameKey.isNotEmpty() && nameKey==cached.name
        }
        // A temperature-only delta can arrive before the first complete job identity.
        if(restored && !same){
            job=JobRecord()
            restored=false
        }
        if(!starting && job.timing==PrintTiming() && same && (!r.printing || old.end==null)){
            job=cached
            restored=true
        }
        val prior=job.timing
        val start=if(prior.end!=null)prior.start ?: reportedStart?.takeIf{it<=prior.end}
            else reportedStart ?: prior.start ?: at.takeIf { starting && continuous }
        // Never interpret a snapshot of FINISH on connect as a new completion event.
        val end=if(r.printing)null else prior.end
            ?: delta.stamp("gcode_end_time",at)?.takeIf { start==null || it>=start }
            ?: at.takeIf { ending && continuous && (start==null || it>=start) }
        job=JobRecord(nameKey.ifEmpty{job.name},taskId.ifEmpty{job.id},PrintTiming(start,end))
        if(ending)restored=false
        if(starting || job.timing!=PrintTiming() || (!first && job.name.isNotEmpty()) ||
            (r.printing && old.end!=null))remember(job)
        return job.timing
    }

    private fun remember(next:JobRecord){
        if(next==cached)return
        cached=next
        save(if(next.timing==PrintTiming())null else next.encode())
    }
}
