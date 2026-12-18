package com.daxiaamu.bambumonitor

import kotlin.math.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

// A binary surface net. Each occupied/empty transition contributes an oriented
// quad. Adjacent quads share corners even across changes of filament or layer.
// Each group in faces is [a,b,c,d,source voxel], with indices in float offsets.
internal class SurfaceMesh private constructor(
    private val xyz:FloatArray, private val normals:FloatArray, private val faces:IntArray
) {
    companion object {
        private const val THIN_X=1 shl 24
        private const val THIN_Y=1 shl 25
        private const val THIN_Z=1 shl 26
        // Bound allocations even for sparse infill with millions of exposed faces.
        private const val MAX_FACES=420_000
        fun build(nx:Int,ny:Int,nz:Int,data:ByteArray,points:IntArray,count:Int,job:Job?):SurfaceMesh? {
            if(count !in 1..MAX_FACES)return null
            val runtime=Runtime.getRuntime()
            val available=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
            if(available<96L*count+32L*1024*1024)return null
            val faces=IntArray(count*5)
            val vertices=IntArray(min(count*2,MAX_FACES))
            val stride=nx+1
            val plane=stride*(ny+1)
            val index=IntArray(plane*2)
            var n=0
            var f=0
            var k=-1
            var thin=0
            fun corner(i:Int,key:Int):Int {
                val idx=if(i>=2*plane)i-2*plane else i
                if(index[idx]==0){
                    if(n==vertices.size)return -1
                    vertices[n]=key
                    index[idx]=++n
                }
                if(thin!=0)vertices[index[idx]-1]=vertices[index[idx]-1] or thin
                return (index[idx]-1)*3
            }
            fun face(p:Int,base:Int,u:Int,v:Int,key:Int,du:Int,dv:Int){
                faces[f++]=corner(base,key)
                faces[f++]=corner(base+u,key+du)
                faces[f++]=corner(base+u+v,key+du+dv)
                faces[f++]=corner(base+v,key+dv)
                faces[f++]=p
            }
            // The point list is sorted by z. Only two index planes are live at a time.
            for(p in points){
                val x=p and 255;val y=(p ushr 8) and 255;val z=(p ushr 16) and 255
                while(k<z){
                    job?.ensureActive()
                    val next=(++k+1)%2*plane
                    index.fill(0,next,next+plane)
                }
                val t=(z*ny+y)*nx+x
                val b=z%2*plane+y*stride+x
                val key=p and 0xffffff
                thin=0
                if((x==0 || data[t-1].toInt()==0) && (x==nx-1 || data[t+1].toInt()==0))thin=thin or THIN_X
                if((y==0 || data[t-nx].toInt()==0) && (y==ny-1 || data[t+nx].toInt()==0))thin=thin or THIN_Y
                if((z==0 || data[t-nx*ny].toInt()==0) && (z==nz-1 || data[t+nx*ny].toInt()==0))thin=thin or THIN_Z
                if(x==0 || data[t-1].toInt()==0)face(p,b,plane,stride,key,65536,256)
                if(x==nx-1 || data[t+1].toInt()==0)face(p,b+1,stride,plane,key+1,256,65536)
                if(y==0 || data[t-nx].toInt()==0)face(p,b,1,plane,key,1,65536)
                if(y==ny-1 || data[t+nx].toInt()==0)face(p,b+stride,plane,1,key+256,65536,1)
                if(z==0 || data[t-nx*ny].toInt()==0)face(p,b,stride,1,key,256,1)
                if(z==nz-1 || data[t+nx*ny].toInt()==0)face(p,b+plane,1,stride,key+65536,1,256)
                if(n==vertices.size)return null
            }
            check(f==faces.size)
            val xyz=FloatArray(3*n)
            val weight=FloatArray(n)
            for(i in 0 until n){
                val key=vertices[i]
                xyz[i*3]=(key and 255).toFloat()
                xyz[i*3+1]=((key ushr 8) and 255).toFloat()
                xyz[i*3+2]=((key ushr 16) and 255).toFloat()
            }
            for(i in faces.indices step 5)for(j in i..i+3)weight[faces[j]/3]++
            for(i in weight.indices)weight[i]=.72f/weight[i]
            val mesh=SurfaceMesh(xyz,FloatArray(3*n),faces)
            val tmp=FloatArray(3*n)
            repeat(14){
                job?.ensureActive()
                mesh.relax(xyz,tmp,weight,vertices)
            }
            for(i in xyz.indices step 3){
                xyz[i]-=nx*.5f;xyz[i+1]-=ny*.5f;xyz[i+2]-=nz*.5f
            }
            mesh.computeNormals()
            repeat(6){
                job?.ensureActive()
                mesh.relax(mesh.normals,tmp,weight,null)
            }
            for(i in mesh.normals.indices step 3){
                val normal=mesh.normals
                val x=normal[i];val y=normal[i+1];val z=normal[i+2]
                val length=sqrt(x*x+y*y+z*z).coerceAtLeast(.00001f)
                normal[i]/=length;normal[i+1]/=length;normal[i+2]/=length
            }
            return mesh
        }
    }

    // Closed, consistently wound faces visit each directed edge once. Limit
    // displacement from the original grid to avoid shrinking holes and thin walls.
    private fun relax(values:FloatArray,sum:FloatArray,weight:FloatArray,anchors:IntArray?){
        sum.fill(0f)
        for(i in faces.indices step 5){
            var a=faces[i+3]
            for(j in i..i+3){
                val b=faces[j]
                sum[a]+=values[b];sum[a+1]+=values[b+1];sum[a+2]+=values[b+2]
                a=b
            }
        }
        for(v in weight.indices){
            val i=v*3
            val w=weight[v]
            for(axis in 0..2){
                val t=i+axis
                var value=values[t]*.28f+sum[t]*w
                if(anchors!=null){
                    val origin=((anchors[v] ushr (axis*8)) and 255).toFloat()
                    val limit=if(anchors[v] and (THIN_X shl axis)!=0).28f else .78f
                    value=value.coerceIn(origin-limit,origin+limit)
                }
                values[t]=value
            }
        }
    }

    private fun computeNormals(){
        for(i in faces.indices step 5){
            val a=faces[i];val b=faces[i+1];val c=faces[i+2];val d=faces[i+3]
            val x=xyz[c]-xyz[a];val y=xyz[c+1]-xyz[a+1];val z=xyz[c+2]-xyz[a+2]
            val u=xyz[d]-xyz[b];val v=xyz[d+1]-xyz[b+1];val w=xyz[d+2]-xyz[b+2]
            for(j in i..i+3){
                val o=faces[j]
                normals[o]+=y*w-z*v;normals[o+1]+=z*u-x*w;normals[o+2]+=x*v-y*u
            }
        }
    }

    fun draw(out:IntArray,depth:FloatArray,w:Int,h:Int,a:Float,b:Float,c:Float,d:Float,
        unit:Float,colors:IntArray,level:Int,nz:Int){
        val frame=FloatArray(xyz.size/3*4)
        for(i in xyz.indices step 3){
            val j=i/3*4
            val y=xyz[i+1]*a-xyz[i]*b
            frame[j]=w*.5f+(xyz[i]*a+xyz[i+1]*b)*unit
            frame[j+1]=h*.5f-(y*d+xyz[i+2]*c)*unit
            frame[j+2]=(xyz[i+2]*d-y*c)*unit
            val ny=normals[i+1]*a-normals[i]*b
            val dx=normals[i]*a+normals[i+1]*b
            val dy=-(ny*d+normals[i+2]*c)
            val dz=normals[i+2]*d-ny*c
            frame[j+3]=studioLight(dx,dy,dz,frame[j+1]/h)
        }
        val cut=when{
            level>=nz-1 -> Float.POSITIVE_INFINITY
            level<0 -> Float.NEGATIVE_INFINITY
            else -> (level+1-nz*.5f)*unit
        }
        val canvas=Raster(w,h,out,depth,frame,c,d,cut,1f/unit)
        for(i in faces.indices step 5){
            val p=faces[i+4]
            val rgb=colors[p ushr 24]
            val a0=faces[i]/3*4;val a1=faces[i+1]/3*4
            val a2=faces[i+2]/3*4;val a3=faces[i+3]/3*4
            canvas.triangle(a0,a1,a2,rgb)
            canvas.triangle(a0,a2,a3,rgb)
        }
    }

    private class Raster(val w:Int,val h:Int,val out:IntArray,val depth:FloatArray,val v:FloatArray,
        val cosPitch:Float,val sinPitch:Float,val cut:Float,val inverseScale:Float){
        fun triangle(a:Int,b:Int,c:Int,color:Int){
            val x=v[a];val y=v[a+1]
            val bx=v[b]-x;val by=v[b+1]-y
            val cx=v[c]-x;val cy=v[c+1]-y
            val area=bx*cy-by*cx
            val back=area>0f
            if(abs(area)<.00001f || back && (sinPitch<=0f || !cut.isFinite()))return
            val left=max(0,ceil(minOf(x,v[b],v[c])).toInt())
            val right=min(w-1,maxOf(x,v[b],v[c]).toInt())
            val top=max(0,ceil(minOf(y,v[b+1],v[c+1])).toInt())
            val bottom=min(h-1,maxOf(y,v[b+1],v[c+1]).toInt())
            val inv=1f/area
            for(j in top..bottom){
                val dy=j-y
                for(i in left..right){
                    val dx=i-x
                    val s=(dx*cy-dy*cx)*inv
                    val t=(dy*bx-dx*by)*inv
                    if(s<-.0001f || t<-.0001f || s+t>1.0001f)continue
                    val at=j*w+i
                    val u=1f-s-t
                    val z=u*v[a+2]+s*v[b+2]+t*v[c+2]
                    // Clip triangles in model space. If the first intersection below
                    // the cut exits the solid, the ray crossed the layer inside it.
                    val future=z*sinPitch-(j-h*.5f)*cosPitch>cut
                    if(back && future)continue
                    val distance=z*inverseScale-if(future)3000f else 0f
                    if(distance<=depth[at])continue
                    depth[at]=distance
                    val light=if(back)1.12f else u*v[a+3]+s*v[b+3]+t*v[c+3]
                    out[at]=litColor(color,light,future)
                }
            }
        }
    }
}

internal fun studioLight(x:Float,y:Float,z:Float,row:Float):Float {
    val light=-x*.46f-y*.72f+z*.52f
    val gloss=max(0f,-x*.27f-y*.41f+z*.87f)
    val g2=gloss*gloss
    val g4=g2*g2
    val rim=1f-z.coerceIn(0f,1f)
    return .53f+.47f*max(-.43f,light)+.10f*(.5f-row)+.15f*g4*g4*g4+.16f*rim*rim
}

internal fun litColor(rgb:Int,gain:Float,future:Boolean):Int {
    val spec=6+max(0,((gain-.98f)*165).toInt())
    if(future){
        val gray=(gain*148+spec).toInt().coerceIn(65,223)
        return (0x87 shl 24) or (gray shl 16) or ((gray+14) shl 8) or (gray+24)
    }
    val red=min(255,(((rgb ushr 16) and 255)*gain).toInt()+spec)
    val green=min(255,(((rgb ushr 8) and 255)*gain).toInt()+spec)
    val blue=min(255,((rgb and 255)*gain).toInt()+spec)
    return 0xff000000.toInt() or (red shl 16) or (green shl 8) or blue
}
