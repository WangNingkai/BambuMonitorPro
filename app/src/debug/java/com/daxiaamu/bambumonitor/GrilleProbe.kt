package com.daxiaamu.bambumonitor

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File

// Local debug entry point for an offscreen Filament test, no Activity or printer.
internal object GrilleProbe {
    @JvmStatic fun main(args:Array<String>){
        val dir=File(args[0])
        val model=Toolpath().build{File(dir,"grille.gcode").inputStream()}!!
        val palette=intArrayOf(0x55d6bd)
        val w=1200;val h=760
        fun save(b:Bitmap,name:String){
            val canvas=android.graphics.Canvas(b)
            canvas.drawColor(Color.rgb(21,32,42),android.graphics.PorterDuff.Mode.DST_OVER)
            File(dir,"$name.png").outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)}
        }
        println("Grid paths "+model.paths.geometry().count)
        val compact=model.paths.geometry().apply{compact(model.lastLevel)}
        println("Prisms "+compact.count)
        FilamentPreview.open(64*1024*1024).use{f->
            f.configure(model.paths,palette,File(dir,"spool.filamat").readBytes())
            for(name in listOf("gpu","partial","top","zoom","repeat","drag","drag2","still")){
                val top=name=="top"
                val partial=name=="partial"
                val t=System.nanoTime()
                val drag=name.startsWith("drag")
                val image=f.render(if(drag)632 else w,if(drag)400 else h,if(top)0f else if(drag).57f else .42f,if(top)1.52f else .72f,
                    if(partial)model.level(28,100,null) else model.lastLevel,if(name=="zoom")2f else 1f,if(drag)632 else w)
                println("$name ${(System.nanoTime()-t)/1000000} ms")
                if(drag){image.recycle();continue}
                val pixels=IntArray(w*h)
                image.getPixels(pixels,0,w,0,0,w,h)
                check(pixels.count{it ushr 24>200}>1000)
                if(partial)check(pixels.count{it ushr 24 in 125..145}>1000)
                if(top)println("central gaps="+(180..992).count{x->
                    pixels[h/2*w+x] ushr 24<128 && pixels[h/2*w+x-1] ushr 24>=128})
                save(image,name)
                image.recycle()
            }
        }
        println("OK")
    }
}
