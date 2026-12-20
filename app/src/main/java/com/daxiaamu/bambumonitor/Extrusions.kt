package com.daxiaamu.bambumonitor

import kotlin.math.*

// Four corners of the extrusion footprint, lower/upper Z and tool, all in 22 bytes.
// Unsigned fixed point covers [-8, 319] mm at 5 µm, independent of the plate size.
internal class Extrusions private constructor(count:Int) {
    companion object {
        private const val STEP=11
        private fun fixed(mm:Double)=((mm+8)*200).roundToInt()
        fun allocate(count:Int):Extrusions? {
            val rt=Runtime.getRuntime()
            val free=rt.maxMemory()-rt.totalMemory()+rt.freeMemory()
            if(count !in 1..1_500_000 || free<count*STEP*2L+48L*1024*1024)return null
            return Extrusions(count)
        }
    }

    private val data=ShortArray(count*STEP)
    private var size=0
    private var start=0
    private var lastX=Double.NaN
    private var lastY=0.0
    private var firstX=0.0
    private var firstY=0.0
    private var firstDx=0.0
    private var firstDy=0.0
    private var prevDx=0.0
    private var prevDy=0.0
    private var radius=0.0
    private var bottom=Int.MAX_VALUE
    private var top=0
    private var firstTop=Int.MAX_VALUE
    private var left=Double.POSITIVE_INFINITY
    private var right=-left
    private var front=left
    private var back=right
    val levels get()=if(size==0)0 else top-firstTop+1
    fun relativeZ(z:Int)=z-firstTop

    private fun ends(i:Int,x:Double,y:Double,u:Double,v:Double){
        data[i]=fixed(x+u).toShort(); data[i+1]=fixed(y+v).toShort()
        data[i+2]=fixed(x-u).toShort(); data[i+3]=fixed(y-v).toShort()
    }

    // Share the cross-section of successive moves. Limit the miter on tight
    // reversals and on short segments so the inner edge cannot fold over.
    private fun join(i:Int,j:Int,x:Double,y:Double,ax:Double,ay:Double,bx:Double,by:Double){
        val a=hypot(ax,ay);val b=hypot(bx,by)
        val dot=(ax*bx+ay*by)/(a*b)
        if(dot<-.5 || radius*abs(ax*by-ay*bx)>.49*min(a,b)*a*b*(1+dot))return
        val k=radius/(1+dot)
        val u=-(ay/a+by/b)*k;val v=(ax/a+bx/b)*k
        ends(i,x,y,u,v)
        ends(j,x,y,u,v)
    }

    fun add(x:Double,y:Double,ex:Double,ey:Double,z:Double,width:Double,height:Double,tool:Int):Int {
        val dx=ex-x;val dy=ey-y
        val len=hypot(dx,dy)
        val hi=fixed(z);val lo=fixed(z-height)
        val r=width*.5
        val u=-dy*r/len;val v=dx*r/len
        val i=size
        if(i>=data.size)throw DeviceError("切片内容已更改")
        size+=STEP
        ends(i,x-v,y+u,u,v)
        ends(i+4,ex+v,ey-u,u,v)
        data[i+8]=lo.toShort();data[i+9]=hi.toShort();data[i+10]=tool.toShort()
        if(x==lastX && y==lastY && r==radius && data[i-2]==hi.toShort() && data[i-3]==lo.toShort() && data[i-1].toInt()==tool){
            join(i-STEP+4,i,x,y,prevDx,prevDy,dx,dy)
        }else{
            start=i;firstX=x;firstY=y;firstDx=dx;firstDy=dy
        }
        radius=r;lastX=ex;lastY=ey;prevDx=dx;prevDy=dy
        if(ex==firstX && ey==firstY){
            join(i+4,start,ex,ey,dx,dy,firstDx,firstDy)
            lastX=Double.NaN
        }
        left=min(left,min(x,ex)-r);right=max(right,max(x,ex)+r)
        front=min(front,min(y,ey)-r);back=max(back,max(y,ey)+r)
        bottom=min(bottom,lo);top=max(top,hi);firstTop=min(firstTop,hi)
        return hi
    }

    fun geometry():PrintGeometry = PrintGeometry(data,size/STEP,
        fixed((right+left)*.5),fixed((back+front)*.5),(top+bottom)*.5f,
        ((right-left)*200).toFloat(),((back-front)*200).toFloat(),(top-bottom).toFloat(),firstTop)
}
