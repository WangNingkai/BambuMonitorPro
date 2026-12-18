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
    private var budget=0L
    private var grid:ByteArray?=null
    private var x0=Double.POSITIVE_INFINITY
    private var y0=x0
    private var z0=x0
    private var x1=-x0
    private var y1=-x0
    private var z1=-x0
    private var scale=1.0
    private var nx=0
    private var ny=0
    private var nz=0
    private var width=0.42
    private var height=0.2
    private val line=CharArray(2048)
    private var pos=0
    private var size=0

    private fun move(ax:Double,ay:Double,bx:Double,by:Double){
        if(skip || flush || lineNo<from || ax !in -2.0..258.0 || ay !in -2.0..258.0 ||
            bx !in -2.0..258.0 || by !in -2.0..258.0 || z !in 0.0..260.0)return
        val data=grid
        if(data==null){
            x0=min(x0,min(ax,bx));x1=max(x1,max(ax,bx))
            y0=min(y0,min(ay,by));y1=max(y1,max(ay,by))
            z0=min(z0,z);z1=max(z1,z)
            return
        }
        val dx=(bx-ax)*scale
        val dy=(by-ay)*scale
        val steps=max(1,ceil(max(abs(dx),abs(dy))).toInt())
        val left=(ax-x0)*scale+0.5
        val back=(ay-y0)*scale+0.5
        val top=((z-z0)*scale+0.5).toInt().coerceIn(0,nz-1)
        if(nextLayer && levels.size<10000){levels+=top;nextLayer=false}
        val base=max(0,top-max(1,(height*scale).roundToInt())+1)
        val rad=(width*scale*0.5).toInt().coerceIn(0,3)
        val ink=(tool+1).toByte()
        // A sub-grid extrusion sampled at voxel centres can alternate between
        // diagonally touching cells. Cover the two cells straddling each axis
        // so thin perimeter loops form continuous walls in the preview.
        val span=max(2,2*rad+1)
        val offset=(span-1)*.5
        budget+=(steps+1)*(top-base+1)*span*span
        if(budget>100_000_000)throw DeviceError("模型过于复杂")
        for(i in 0..steps){
            val u=floor(left+dx*i/steps-offset).toInt()
            val v=floor(back+dy*i/steps-offset).toInt()
            for(k in base..top)for(j in max(0,v)..min(ny-1,v+span-1))
                for(l in max(0,u)..min(nx-1,u+span-1))data[(k*ny+j)*nx+l]=ink
        }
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
                if(!firstLayer && grid==null){
                    // Discard nozzle priming lines before the slicer's first layer marker.
                    from=lineNo
                    x0=Double.POSITIVE_INFINITY;y0=x0;z0=x0;x1=-x0;y1=-x0;z1=-x0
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
                val count=ceil(abs(angle)*sqrt(radius/0.3)).toInt().coerceIn(2,384)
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
    fun build(job:Job?=null,open:()->InputStream):Cloud?{
        open().use{scan(it,job)}
        if(!x0.isFinite())return null
        scale=min(12.0,211.0/max(1.0,maxOf(x1-x0,y1-y0,z1-z0)))
        nx=((x1-x0)*scale).roundToInt()+1
        ny=((y1-y0)*scale).roundToInt()+1
        nz=((z1-z0)*scale).roundToInt()+1
        val data=ByteArray(nx*ny*nz)
        grid=data
        nextLayer=false
        open().use{scan(it,job)}
        grid=null
        return Cloud.surface(nx,ny,nz,data,job,levels.toIntArray())
    }
}

internal suspend fun readModel(file:File,plate:Plate):Cloud?=withContext(Dispatchers.Default){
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
