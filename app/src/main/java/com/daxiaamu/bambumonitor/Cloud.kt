package com.daxiaamu.bambumonitor

import kotlin.math.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

// A compact surface extracted from deposited material, with the filament index in the high byte.
// CPU depth buffer also works on devices without a particular OpenGL extension.
internal class Cloud(val nx:Int,val ny:Int,val nz:Int,val points:IntArray,val layerTop:IntArray=IntArray(0),
    private val mesh:SurfaceMesh?=null){
    companion object {
        fun surface(nx:Int,ny:Int,nz:Int,data:ByteArray,job:Job?=null,layerTop:IntArray=IntArray(0)):Cloud?{
            val plane=nx*ny
            var count=0
            var faces=0
            for(k in 0 until nz){
                job?.ensureActive()
                for(j in 0 until ny)for(i in 0 until nx){
                    val p=(k*ny+j)*nx+i
                    if(data[p].toInt()==0)continue
                    val before=faces
                    if(i==0 || data[p-1].toInt()==0)faces++
                    if(i==nx-1 || data[p+1].toInt()==0)faces++
                    if(j==0 || data[p-nx].toInt()==0)faces++
                    if(j==ny-1 || data[p+nx].toInt()==0)faces++
                    if(k==0 || data[p-plane].toInt()==0)faces++
                    if(k==nz-1 || data[p+plane].toInt()==0)faces++
                    if(faces==before)data[p]=-1 else count++
                }
            }
            if(count==0)return null
            val step=(count+999999)/1000000
            val xyz=IntArray((count+step-1)/step)
            var n=0
            for(p in data.indices){
                val t=data[p].toInt()
                if(t>0 && n++%step==0)
                    xyz[(n-1)/step]=(p%nx) or ((p/nx%ny) shl 8) or ((p/plane) shl 16) or ((t-1) shl 24)
            }
            return Cloud(nx,ny,nz,xyz,layerTop,SurfaceMesh.build(nx,ny,nz,data,xyz,faces,job))
        }

        // Procedural examples are used exclusively in demo mode.
        val vase by lazy {
            val block=ByteArray(160*160*204)
            for(k in 0..203){
                val t=k/203.0
                for(i in 0..719){
                    val a=i*PI/360
                    val r=43+24*sin(t*PI*1.65+0.25)+21*t.pow(9)+
                        7*(0.5+0.5*cos(15*a-17*t)).pow(0.55)
                    val x=cos(a);val y=sin(a)
                    for(d in 0..if(k<4)r.toInt() else 5){
                        val u=(79.5+(r-d)*x).roundToInt()
                        val v=(79.5+(r-d)*y).roundToInt()
                        block[(k*160+v)*160+u]=1
                    }
                }
            }
            surface(160,160,204,block)!!
        }
        fun sample(which:Int):Cloud{
            if(which==0)return vase
            val data=ByteArray(180*112*144)
            for(k in 0..143)for(j in 0..111)for(i in 0..179){
                val x=min(i,179-i)
                val hole=(x-32)*(x-32)
                val part=when(which){
                    1 -> k<13 && hole+(j-31)*(j-31)>175 ||
                        j>=99 && hole+(k-111)*(k-111)>175 ||
                        x in 12..23 && k<j+3
                    2 -> k<14 || x<12 && (k<95 || (j-56)*(j-56)+(k-95)*(k-95)<2200)
                        && (j-56)*(j-56)+(k-95)*(k-95)>625
                    else -> i in 34..145 && k<112 && (i-90)*(i-90)+(j-56)*(j-56)>680
                }
                if(part)data[(k*112+j)*180+i]=1
            }
            return surface(180,112,144,data)!!
        }
    }

    fun level(layer:Int?,total:Int?,percent:Int?):Int{
        if(layer!=null && total!=null && total>0){
            if(layer<=0)return -1
            if(layer>=total)return nz-1
            if(layerTop.size==total)return layerTop[layer-1]
            return ((nz-1)*layer.toFloat()/total).roundToInt()
        }
        return if(percent==null || percent>=100)nz-1 else nz*percent.coerceIn(0,100)/100-1
    }

    fun render(w:Int,h:Int,yaw:Float,pitch:Float,colors:IntArray,level:Int=nz-1):IntArray {
        val out=IntArray(w*h)
        val depth=FloatArray(w*h){-10000f}
        val a=cos(yaw);val b=sin(yaw);val c=cos(pitch);val d=sin(pitch)
        val mx=(nx-1)*.5f;val my=(ny-1)*.5f;val mz=(nz-1)*.5f
        val spanX=nx*abs(a)+ny*abs(b)
        val spanY=(nx*abs(b)+ny*abs(a))*abs(d)+nz*abs(c)
        val unit=min((w-12)/max(1f,spanX),(h-12)/max(1f,spanY))*.96f
        if(mesh!=null){
            mesh.draw(out,depth,w,h,a,b,c,d,unit,colors,level,nz)
            return out
        }
        val radius=(unit*1.03f).coerceIn(1.16f,12f)
        val r2=radius*radius
        for(p in points){
            val x=(p and 255)-mx;val y=((p ushr 8) and 255)-my;val z=((p ushr 16) and 255)-mz
            val dy=y*a-x*b
            val u=w*.5f+(x*a+y*b)*unit
            val v=h*.5f-(dy*d+z*c)*unit
            val future=((p ushr 16) and 255)>level
            // Project the pending layers behind the deposited material as a translucent guide.
            val distance=(z*d-dy*c)*unit-if(future)3000f else 0f
            val rgb=colors[(p ushr 24)]
            for(j in max(0,ceil(v-radius).toInt())..min(h-1,(v+radius).toInt())){
                val q=(v-j)*(v-j)
                for(i in max(0,ceil(u-radius).toInt())..min(w-1,(u+radius).toInt())){
                    val s=q+(u-i)*(u-i)
                    if(s>r2)continue
                    val at=j*w+i
                    val front=distance-s/(2*radius)
                    if(front>depth[at]){depth[at]=front;out[at]=rgb}
                }
            }
        }
        // Dense infill can exceed the mesh budget. Smooth only depth on this path,
        // keeping the original silhouette, filament IDs and layer coverage intact.
        val scale=max(1f,unit)
        val reach=(3.5f*scale).roundToInt().coerceIn(3,18)
        val kernel=FloatArray(reach+1){exp(-3f*it*it/(reach*reach))}
        val tmp=FloatArray(depth.size)
        filterDepth(depth,tmp,w,h,1,kernel,scale)
        filterDepth(tmp,depth,w,h,w,kernel,scale)
        val step=(1.55f*scale).roundToInt().coerceIn(2,8)
        val cutoff=step*4f
        for(y in 0 until h)for(x in 0 until w){
            val i=y*w+x
            val z=depth[i]
            if(z< -9000f)continue
            val left=depth[i-min(x,step)]-z
            val right=depth[i+min(w-1-x,step)]-z
            val up=depth[i-min(y,step)*w]-z
            val down=depth[i+min(h-1-y,step)*w]-z
            val dx=slope(left,right,cutoff)
            val dy=slope(up,down,cutoff)
            val dz=2f*step
            val norm=1f/sqrt(dx*dx+dy*dy+dz*dz)
            val gain=studioLight(dx*norm,dy*norm,dz*norm,y.toFloat()/h)
            out[i]=litColor(out[i],gain,z< -1500f)
        }
        return out
    }

    private fun slope(a:Float,b:Float,limit:Float):Float = when {
        abs(a)>limit -> if(abs(b)>limit)0f else -2*b
        abs(b)>limit -> 2*a
        else -> a-b
    }

    private fun filterDepth(src:FloatArray,dst:FloatArray,w:Int,h:Int,stride:Int,
        weights:FloatArray,scale:Float){
        val maxStep=weights.lastIndex
        val invRange=1f/(8f*scale)
        for(y in 0 until h)for(x in 0 until w){
            val i=y*w+x
            val z=src[i]
            if(z< -9000f){dst[i]=z;continue}
            val start=if(stride==1)x else y
            val end=if(stride==1)w-1-x else h-1-y
            var sum=0f
            var mass=1f
            for(k in -min(start,maxStep)..min(end,maxStep)){
                if(k==0)continue
                val delta=src[i+k*stride]-z
                val t=delta*invRange
                if(abs(t)>=1f)continue
                val gate=1f-t*t
                val weight=weights[abs(k)]*gate*gate
                sum+=weight*delta
                mass+=weight
            }
            dst[i]=z+sum/mass
        }
    }
}
