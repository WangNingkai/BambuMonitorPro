package com.daxiaamu.bambumonitor

import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import kotlin.math.*
import kotlinx.coroutines.*

internal const val PREVIEW_BYTES=128L*1024*1024

// Read only deposition moves. Never execute printer macros or unpack archive paths.
internal class Toolpath(private val usage:UsageScan?=null) {
    private var x=Double.NaN
    private var y=Double.NaN
    private var z=0.0
    private var e=0.0
    private var relative=false
    private var relativeE=false
    private var tool=0
    private var skip=false
    private var flush=false
    private var lineNo=0
    private val levels=ArrayList<Int>()
    private var nextLayer=false
    private var from=0
    private var firstLayer=false
    private var segments=0
    private var paths:Extrusions?=null
    private var width=0.42
    private var height=0.2
    private val line=CharArray(2048)
    private var pos=0
    private var size=0

    private fun move(ax:Double,ay:Double,bx:Double,by:Double){
        if(skip || flush || lineNo<from || abs(ax-bx)+abs(ay-by)<.0001 || ax !in -2.0..258.0 || ay !in -2.0..258.0 ||
            bx !in -2.0..258.0 || by !in -2.0..258.0 || z !in 0.0..260.0)return
        val path=paths
        if(path!=null){
            val top=path.add(ax,ay,bx,by,z,width,height,tool)
            if(nextLayer && levels.size<10000){levels+=top;nextLayer=false}
            return
        }
        segments++
    }

    private fun number():Double {
        while(pos<size && line[pos]==' ')pos++
        val neg=pos<size && line[pos]=='-'
        if(neg || pos<size && line[pos]=='+')pos++
        var n=0.0
        var divisor=1.0
        var dot=false
        val start=pos
        while(pos<size){
            val c=line[pos]
            if(c=='.' && !dot)dot=true
            else if(c in '0'..'9'){
                n=n*10+(c-'0')
                if(dot)divisor*=10
            }else break
            pos++
        }
        return if(start==pos || n>1e18)Double.NaN else (if(neg)-n else n)/divisor
    }
    private fun comment(){
        val s=String(line,pos,size-pos).trim().lowercase()
        if(usage!=null){usage.comment(s);return}
        when {
            s.startsWith("feature:") || s.startsWith("type:") -> {
                val type=s.substringAfter(':').trim()
                skip=type.contains("skirt") || type.contains("brim") || type.contains("prime tower") ||
                    type.contains("wipe tower") || type.contains("custom") || type.contains("purge")
            }
            s=="flush_start" || s=="wipe_start" ->flush=true
            s=="flush_end" || s=="wipe_end" ->flush=false
            s=="change_layer" || s=="layer_change" || s.startsWith("layer num/total_layer_count:") ||
                s.startsWith("layer:") -> {
                if(!firstLayer && paths==null){
                    // Discard nozzle priming lines before the slicer's first layer marker.
                    from=lineNo
                    segments=0
                }
                nextLayer=true
                firstLayer=true
                skip=false
            }
            s.startsWith("line_width:") || s.startsWith("width:") ->
                s.substringAfter(':').trim().toDoubleOrNull()?.takeIf{it in 0.1..1.5}?.let{width=it}
            s.startsWith("layer_height:") || s.startsWith("height:") ->
                s.substringAfter(':').trim().toDoubleOrNull()?.takeIf{it in 0.03..0.8}?.let{height=it}
        }
    }
    private fun parse(){
        pos=0
        while(pos<size && line[pos]<=' ')pos++
        if(pos==size)return
        val op=line[pos++].uppercaseChar()
        if(op==';'){comment();return}
        if(op!='G' && op!='M' && op!='T')return
        val cmd=number()
        if(!cmd.isFinite())return
        if(op=='T'){if(cmd in 0.0..63.0)tool=cmd.toInt();return}
        if(op=='M'){
            if(usage!=null && cmd==73.0){
                while(pos<size){
                    val tag=line[pos++].uppercaseChar()
                    if(tag==';')break
                    if(tag=='P'){val p=number();if(p.isFinite())usage.mark(p.toInt());break}
                }
            }
            if(cmd==82.0)relativeE=false
            if(cmd==83.0)relativeE=true
            return
        }
        if(cmd==90.0 || cmd==91.0){relative=cmd==91.0;return}
        if(cmd!=0.0 && cmd!=1.0 && cmd!=2.0 && cmd!=3.0 && cmd!=92.0)return
        var a=x;var b=y;var c=z;var extrusion=0.0;var i=0.0;var j=0.0
        val add=relative && cmd!=92.0
        while(pos<size){
            val tag=line[pos++].uppercaseChar()
            if(tag==';' || tag=='*')break
            if(tag<=' ')continue
            val v=number()
            if(!v.isFinite())continue
            when(tag){
                'X' -> a=if(add)x+v else v
                'Y' -> b=if(add)y+v else v
                'Z' -> c=if(add)z+v else v
                'I' -> i=v
                'J' -> j=v
                'E' -> {
                    extrusion=if(relativeE)v else v-e
                    e=if(relativeE && cmd!=92.0)e+v else v
                }
            }
        }
        if(usage!=null){if(cmd!=92.0)usage.extrude(tool,extrusion);return}
        z=c
        if(cmd!=92.0 && extrusion>0 && x.isFinite() && y.isFinite()){
            val radius=hypot(i,j)
            if((cmd==2.0 || cmd==3.0) && radius in 0.001..1000.0){
                val cx=x+i;val cy=y+j
                val start=atan2(-j,-i)
                var angle=atan2(b-cy,a-cx)-start
                if(cmd==2.0 && angle>=0)angle-=2*PI
                if(cmd==3.0 && angle<=0)angle+=2*PI
                // Adjacent small concentric arcs need the same angular grid.
                // Different chords can leave pinholes between touching rings.
                val perTurn=max(96.0,2*PI*sqrt(radius/0.10))
                val count=ceil(abs(angle)/(2*PI)*perTurn).toInt().coerceIn(2,384)
                var px=x;var py=y
                for(step in 1..count){
                    val theta=start+angle*step/count
                    val qx=if(step==count)a else cx+cos(theta)*radius
                    val qy=if(step==count)b else cy+sin(theta)*radius
                    move(px,py,qx,qy);px=qx;py=qy
                }
            }else if(a!=x || b!=y)move(x,y,a,b)
        }
        x=a;y=b
    }

    fun measure(input:InputStream,job:Job?){requireNotNull(usage);scan(input,job)}
    private fun scan(input:InputStream,job:Job?){
        x=Double.NaN;y=x;z=0.0;e=0.0;relative=false;relativeE=false
        tool=0;skip=false;flush=false;lineNo=0;size=0;width=0.42;height=0.2
        var bytes=0L
        val block=ByteArray(65536)
        while(true){
            job?.ensureActive()
            val n=input.read(block)
            if(n<0)break
            bytes+=n
            if(bytes>PREVIEW_BYTES)throw DeviceError("切片过大")
            for(k in 0 until n){
                val ch=block[k].toInt().toChar()
                if(ch=='\n'){
                    lineNo++;if(size<line.size)parse();size=0
                }else if(size<line.size)line[size++]=ch
            }
        }
        if(size in 1 until line.size){lineNo++;parse()}
    }
    fun build(job:Job?=null,open:()->InputStream):PrintModel?{
        open().use{scan(it,job)}
        val path=Extrusions.allocate(segments)?:return null
        paths=path
        nextLayer=false
        try{open().use{scan(it,job)}}finally{paths=null}
        if(path.levels<=0)return null
        return PrintModel(path,IntArray(levels.size){path.relativeZ(levels[it])})
    }
}

internal suspend fun readModel(file:File,plate:Plate):PrintModel?=withContext(Dispatchers.Default){
    val job=coroutineContext[Job]
    if(plate.number==0){
        if(file.length()>PREVIEW_BYTES)return@withContext null
        Toolpath().build(job){file.inputStream()}
    }else ZipFile(file).use{zip->
        val entry=zip.getEntry(plate.entry)?:return@use null
        if(entry.size !in 1..PREVIEW_BYTES)return@use null
        Toolpath().build(job){zip.getInputStream(entry)}
    }
}
