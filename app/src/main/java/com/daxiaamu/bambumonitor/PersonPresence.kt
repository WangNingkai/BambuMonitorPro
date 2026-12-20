package com.daxiaamu.bambumonitor

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One instance per camera stream. The mask contains foreground probabilities, not RGB pixels. */
internal class PersonPresence {
    private var candidateAt:Long?=null
    private var patches=ByteArray(0)
    private var queue=IntArray(0)

    // A clear subject wakes immediately. Confirm smaller or less certain regions on a second frame.
    // Invalid results must not advance the absence timer.
    fun detect(buffer:ByteBuffer,width:Int,height:Int,now:Long):Boolean? {
        if(width !in 4..2048 || height !in 4..2048 || buffer.remaining()!=width*height*4)return null
        val scores=buffer.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
        val cols=width/4
        val rows=height/4
        val count=cols*rows
        if(patches.size!=count){
            patches=ByteArray(count)
            queue=IntArray(count)
        }
        // Average 4x4 patches to reject isolated pixels. Include all edges and allow full coverage.
        for(y in 0 until rows)for(x in 0 until cols){
            var sum=0f
            for(dy in 0..3){
                val start=(4*y+dy)*width+4*x
                for(i in start until start+4){
                    val score=scores[i]
                    if(!score.isFinite())return null
                    sum+=score
                }
            }
            patches[y*cols+x]=when {
                sum>=16*.80f -> 2
                sum>=16*.55f -> 1
                else -> 0
            }
        }
        var candidate=false
        for(start in 0 until count){
            if(patches[start].toInt()==0)continue
            var head=0
            var tail=0
            var strong=0
            fun visit(i:Int){
                if(patches[i].toInt()==0)return
                if(patches[i].toInt()==2)strong++
                patches[i]=0
                queue[tail++]=i
            }
            visit(start)
            while(head<tail){
                val i=queue[head++]
                if(i>=cols)visit(i-cols)
                if(i<count-cols)visit(i+cols)
                if(i%cols!=0)visit(i-1)
                if(i%cols!=cols-1)visit(i+1)
            }
            if(tail*100>=2*count && strong*100>=count){
                candidateAt=now
                return true
            }
            if((tail*200>=count && strong*400>=count) || tail*10>=count)candidate=true
        }
        val previous=candidateAt
        candidateAt=if(candidate)now else null
        return candidate && previous!=null && now-previous in 1..2000
    }
}
