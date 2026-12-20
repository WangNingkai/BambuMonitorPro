package com.daxiaamu.bambumonitor

import kotlin.math.*

internal class PrintModel(val paths:Extrusions,val layerTop:IntArray){
    val lastLevel get()=paths.levels-1
    fun level(layer:Int?,total:Int?,percent:Int?):Int{
        if(layer!=null && total!=null && total>0){
            if(layer<=0)return -1
            if(layer>=total)return lastLevel
            if(layerTop.size==total)return layerTop[layer-1]
            return (lastLevel*layer.toFloat()/total).roundToInt()
        }
        return if(percent==null || percent>=100)lastLevel else paths.levels*percent.coerceIn(0,100)/100-1
    }
}

// Demo plates use the same extrusion geometry and material as real slices.
internal object DemoModels {
    private const val step=.4
    fun sample(which:Int):PrintModel? {
        if(which==0)return vase()
        val layers=when(which){2->142;3->112;else->144}
        val paths=Extrusions.allocate(layers*112*4)?:return null
        val tops=IntArray(layers)
        for(k in 0 until layers){
            val z=(k+1)*step
            for(j in 0 until 112){
                val y=(j+.5)*step
                fun line(left:Double,right:Double){
                    if(right-left<=1.0)return
                    val top=paths.add((left+.5)*step,y,(right-.5)*step,y,z,step,step,0)
                    tops[k]=paths.relativeZ(top)
                }
                when(which){
                    1 -> {
                        // L bracket with two mounting holes on each face and two ribs.
                        if(k<13 || j>=99){
                            val delta=if(k<13)j-31 else k-111
                            val r=sqrt(max(0.0,175.0-delta*delta))
                            if(r==0.0)line(0.0,180.0) else {
                                line(0.0,32-r);line(32+r,148-r);line(148+r,180.0)
                            }
                        }else if(k<j+3){
                            line(12.0,24.0);line(156.0,168.0)
                        }
                    }
                    2 -> {
                        val d=(j-56)*(j-56)+(k-95)*(k-95)
                        if(k<14)line(0.0,180.0)
                        else if((k<95 || d<2200) && d>625){
                            line(0.0,12.0);line(168.0,180.0)
                        }
                    }
                    else -> {
                        val r=sqrt(max(0.0,680.0-(j-56)*(j-56)))
                        if(r==0.0)line(34.0,146.0) else {
                            line(34.0,90-r);line(90+r,146.0)
                        }
                    }
                }
            }
        }
        return PrintModel(paths,tops)
    }

    private fun vase():PrintModel?{
        val layers=204
        val sides=300
        val paths=Extrusions.allocate(layers*sides)?:return null
        val tops=IntArray(layers)
        for(k in tops.indices){
            val t=k.toDouble()/tops.lastIndex
            val base=43+24*sin(t*PI*1.65+.25)+21*t.pow(9)
            var x=0.0;var y=0.0
            for(i in 0..sides){
                val a=2*PI*(i%sides)/sides
                val r=(base+7*(.5+.5*cos(15*a-17*t)).pow(.55))*step
                val u=32+cos(a)*r;val v=32+sin(a)*r
                if(i>0)tops[k]=paths.relativeZ(paths.add(x,y,u,v,(k+1)*step,1.2,step,0))
                x=u;y=v
            }
        }
        return PrintModel(paths,tops)
    }
}
