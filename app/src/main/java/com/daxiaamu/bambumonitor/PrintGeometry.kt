package com.daxiaamu.bambumonitor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

// Each extrusion is a closed prism. One index buffer serves every batch.
// Sorting by top Z lets each draw select a contiguous range for its pass.
internal class PrintGeometry(
    private val data:ShortArray,rawCount:Int,
    private val cx:Int,private val cy:Int,private val cz:Float,
    val sx:Float,val sy:Float,val sz:Float,private val first:Int
) {
    companion object {
        const val BATCH=8192
        const val STRIDE=16
        const val INDICES=36
        private val triangles=intArrayOf(
            0,2,1,0,3,2, 4,5,6,4,6,7,
            0,1,5,0,5,4, 1,2,6,1,6,5,
            2,3,7,2,7,6, 3,0,4,3,4,7)
        fun indices(n:Int):ByteBuffer {
            require(n in 1..BATCH)
            val buf=ByteBuffer.allocateDirect(n*INDICES*2).order(ByteOrder.nativeOrder())
            repeat(n){i->for(t in triangles)buf.putShort((i*8+t).toShort())}
            buf.flip()
            return buf
        }
    }

    private fun at(i:Int)=data[i].toInt() and 65535
    var count=rawCount
        private set
    val vertexBytes get()=count*8*STRIDE
    private val low=ShortArray(count){data[it*11+8]}
    private val end=IntArray(65536)
    private val order=IntArray(count)
    private val span=maxOf(sx,sy,sz)
    private val scale=60000f/span
    init {
        repeat(count){end[at(it*11+9)]++}
        for(i in 1..end.lastIndex)end[i]+=end[i-1]
        val cursor=end.copyOf()
        for(i in count-1 downTo 0)order[--cursor[at(i*11+9)]]=i*11
    }
    fun printed(level:Int)=if(level<0)0 else end[(level+first).coerceAtMost(end.lastIndex)]
    // A direct-mapped cache is sufficient: collisions merely skip a merge.
    // Only join identical footprints of the same tool that touch in Z. The
    // printed/unprinted boundary is always kept, even in a straight column.
    fun compact(level:Int){
        val previous=IntArray(65536){-1}
        val cut=printed(level)
        for(j in order.indices){
            val i=order[j]
            var hash=at(i+10)
            for(k in 0..7)hash=hash*31+at(i+k)
            val bucket=(hash xor (hash ushr 16)) and 65535
            val old=previous[bucket]
            previous[bucket]=j
            if(old<0 || old<cut && j>=cut)continue
            val p=order[old]
            if(data[p+9]!=data[i+8] || data[p+10]!=data[i+10])continue
            if((0..7).any{data[p+it]!=data[i+it]})continue
            low[i/11]=low[p/11]
            order[old]=-1
        }
        end.fill(0)
        count=0
        for(i in order)if(i>=0){
            end[at(i+9)]++
            order[count++]=i
        }
        for(i in 1..end.lastIndex)end[i]+=end[i-1]
    }

    fun unitsPerPixel(fitWidth:Int,h:Int,yaw:Float,pitch:Float,zoom:Float):Double {
        val a=abs(cos(yaw));val b=abs(sin(yaw))
        val sw=sx*a+sy*b
        val sh=(sx*b+sy*a)*abs(sin(pitch))+sz*abs(cos(pitch))
        return max(sw/(fitWidth-12),sh/(h-12))*scale/(32767.0*.96*zoom)
    }

    fun vertices(start:Int,n:Int,colors:IntArray):ByteBuffer {
        require(start>=0 && n in 1..BATCH && start+n<=count)
        val buf=ByteBuffer.allocateDirect(n*8*STRIDE).order(ByteOrder.nativeOrder())
        for(index in start until start+n){
            val i=order[index]
            val rgb=colors[at(i+10)]
            for(layer in 8..9){
                val v=if(layer==8)low[i/11].toInt() and 65535 else at(i+9)
                val z=((v-cz)*scale).roundToInt().coerceIn(-32767,32767).toShort()
                for(j in 0..3){
                    val p=i+when(j){0->0;1->2;2->6;else->4}
                    buf.putShort(((at(p)-cx)*scale).roundToInt().coerceIn(-32767,32767).toShort())
                    buf.putShort(((at(p+1)-cy)*scale).roundToInt().coerceIn(-32767,32767).toShort())
                    buf.putShort(z).putShort(32767)
                    buf.put(0).put(0).put(0).put(127) // identity quaternion
                    buf.put((rgb ushr 16).toByte()).put((rgb ushr 8).toByte()).put(rgb.toByte()).put(-1)
                }
            }
        }
        buf.flip()
        return buf
    }
}
