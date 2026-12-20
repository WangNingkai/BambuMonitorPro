package com.daxiaamu.bambumonitor

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.io.Closeable

// All Filament calls, including shutdown, run on the same preview worker.
internal class PlateRenderer(private val context:Context,private val model:PrintModel,private val colors:IntArray):Closeable {
    private var gpu:FilamentPreview?=null

    // A null frame tells the UI to keep the embedded plate image, if present.
    fun frame(w:Int,h:Int,angle:ViewAngle,level:Int,zoom:Float,fit:Int,job:Job?):Bitmap? {
        job?.ensureActive()
        try{
            val active=gpu?:run{
                val am=context.getSystemService(ActivityManager::class.java)?:return null
                if((am.deviceConfigurationInfo?.reqGlEsVersion?:0)<0x30000 || am.isLowRamDevice)return null
                val budget=(am.memoryClass/4).coerceIn(12,96)*1024*1024
                val shader=context.assets.open("filament/spool.filamat").use{it.readBytes()}
                FilamentPreview.open(budget).also{
                    gpu=it
                    it.configure(model.paths,colors,shader)
                }
            }
            return active.render(w,h,angle.yaw,angle.pitch,level,zoom,fit,job)
        }catch(e:CancellationException){throw e}
        catch(e:LinkageError){Log.w("PlateRenderer","Filament unavailable",e)}
        catch(e:Exception){Log.w("PlateRenderer","Cannot draw plate",e)}
        return null
    }

    override fun close(){
        val active=gpu
        gpu=null
        active?.close()
    }
}
