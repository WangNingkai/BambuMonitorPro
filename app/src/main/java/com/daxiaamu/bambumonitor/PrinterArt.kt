package com.daxiaamu.bambumonitor

import android.content.res.Resources
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

// Keep one sampled transparent image for both modes, even when switching pages.
// The original 3252 x 4708 image is much larger than a landscape phone display.
internal fun printerPhoto(resources:Resources):ImageBitmap {
    val options=BitmapFactory.Options().apply {
        inScaled=false
        inSampleSize=if(minOf(resources.displayMetrics.widthPixels,resources.displayMetrics.heightPixels)<=1120)4 else 2
    }
    return BitmapFactory.decodeResource(resources,R.drawable.p1s_combo,options).asImageBitmap()
}

// Coordinates follow the product photograph, including its slight perspective.
private val plane=IntSize(932,1350)
private fun polygon(vararg xy:Int)=Path().apply{
    moveTo(xy[0].toFloat(),xy[1].toFloat())
    for(i in 2 until xy.size step 2)lineTo(xy[i].toFloat(),xy[i+1].toFloat())
    close()
}
private val glass=polygon(48,571,646,574,646,1277,48,1268)
private val handle=Path().apply{
    addRoundRect(androidx.compose.ui.geometry.RoundRect(577f,880f,665f,911f,
        androidx.compose.ui.geometry.CornerRadius(15f)))
}
private val chamberWindow=Path.combine(PathOperation.Difference,glass,handle)
private val strip=polygon(103,667,214,660,214,683,103,691)
private val nozzle=polygon(420,596,527,596,527,667,420,667)
private val exposure=ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    2.20f,0f,0f,0f,-34f,
    0f,2.30f,0f,0f,-36f,
    0f,0f,2.42f,0f,-38f,
    0f,0f,0f,1f,0f
)))
private val spools=List(4){i->
    val x=listOf(158f,303f,466f,629f)[i]
    val w=listOf(106f,103f,105f,108f)[i]
    Path().apply{
        moveTo(x,202f)
        cubicTo(x+2,115f,x+23,41f,x+45,36f)
        lineTo(x+w+30,32f)
        cubicTo(x+w+10,77f,x+w,159f,x+w,201f)
        close()
    }
}


// Preserve the winding, lid highlights and shadows when matching the AMS colors.
private fun spoolFilter(rgb:String,index:Int):ColorFilter? {
    if(rgb.length!=6)return null
    val c=rgb.toIntOrNull(16) ?: return null
    val mid=listOf(171f,129f,130f,132f)[index]
    val matrix=ColorMatrix()
    for(channel in 0..2){
        val component=(c shr (16-8*channel)) and 255
        val k=(component*.54f+69f)/mid
        matrix[channel,0]=k*.30f
        matrix[channel,1]=k*.55f
        matrix[channel,2]=k*.15f
    }
    return ColorFilter.colorMatrix(matrix)
}

@Composable internal fun PrinterArt(photo:ImageBitmap,r:Report,light:Boolean?,modifier:Modifier){
    val base=(r.tray?.takeIf{it in 0..15}?:0)/4*4
    val reels=remember(r.slots,base,r.trayMask){
        List(4){i->
            val spool=r.slots.find{it.number==base+i}
            val amount=if(spool!=null && !r.hasReel(base+i))0 else spool?.remainingPercent
            (spool?.let{spoolFilter(it.color,i)}) to amount
        }
    }
    val power=animateFloatAsState(if(light==true)1f else 0f,tween(240),label="腔灯亮度")
    Canvas(modifier.semantics{
        contentDescription="P1S 与 AMS 外观"
        stateDescription=when(light){true->"腔灯已开";false->"腔灯已关";null->"腔灯状态未知"}
    }){
        val k=minOf(size.height*.92f/plane.height,size.width*.85f/plane.width)
        val half=466*k
        val middle=size.width*.5f
        val x=(size.width-half-109.dp.toPx()).coerceIn(minOf(middle,half+30.dp.toPx()),middle)
        val center=Offset(x,size.height*.50f)
        val foot=center.y+k*655
        drawRect(Brush.radialGradient(listOf(Color(0xFF627383),Color(0xFF324150),Color(0xFF151E2A)),
            center=Offset(center.x,center.y*.89f),radius=size.height*.94f))
        // Soft contact shadow under the feet on a satin studio floor.
        scale(1f,.12f,Offset(center.x,foot)){
            drawCircle(Brush.radialGradient(listOf(Color(0xD0000409),Color(0x95050A12),Color.Transparent),
                Offset(center.x,foot),740*k),740*k,Offset(center.x,foot))
        }
        translate(center.x-466*k,center.y-675*k){
            scale(k,k,Offset.Zero){
                drawImage(photo,dstSize=plane,filterQuality=FilterQuality.High)
                reels.forEachIndexed { i,(filter,amount)->
                    if(filter!=null || amount!=null)clipPath(spools[i]){
                        val radius=amount?.let(::coilRadius)?:1f
                        if(radius<1f){
                            drawRect(Brush.verticalGradient(listOf(Color(0xFF3E4246),Color(0xFF191E24),Color(0xFF292D33)),32f,205f))
                            drawImage(photo,dstSize=plane,alpha=.13f,filterQuality=FilterQuality.High)
                        }
                        if(amount!=0){
                            scale(1f,radius,Offset(0f,204f)){
                                clipRect(top=33f){
                                    drawImage(photo,dstSize=plane,colorFilter=filter,filterQuality=FilterQuality.High)
                                }
                            }
                        }else{
                            drawRect(Brush.verticalGradient(listOf(Color(0xFF696C70),Color(0xFF24272C)),152f,201f),
                                Offset(0f,152f),androidx.compose.ui.geometry.Size(932f,50f))
                        }
                        if(radius<1f)drawLine(White.copy(.10f),Offset(100f,49f),Offset(790f,45f),5f)
                    }
                }
                if(power.value>0f)chamber(photo,power.value)
            }
        }
    }
}

private fun DrawScope.chamber(photo:ImageBitmap,power:Float){
    val led=Offset(159f,675f)
    val white=Color(0xFFF6FCFF)
    fun glow(at:Offset,radius:Float,color:Color,amount:Float){
        drawCircle(Brush.radialGradient(listOf(color,color.copy(alpha=0f)),at,radius),
            radius,at,alpha=amount*power)
    }
    clipPath(chamberWindow){
        // Relight the underlying detail before adding reflected light and LED bloom.
        drawImage(photo,dstSize=plane,alpha=power*.88f,colorFilter=exposure,filterQuality=FilterQuality.High)
        with(ChamberInterior){
            drawImage(image,dstOffset=androidx.compose.ui.unit.IntOffset(left,top),
                dstSize=IntSize(width,height),alpha=power,filterQuality=FilterQuality.High)
        }
        // Keep the LED bloom local so the recess in the impeller stays dark.
        glow(Offset(235f,732f),247f,Color(0xFFD8EBFF),.13f)
        drawPath(nozzle,Brush.horizontalGradient(listOf(white,Color.Transparent),420f,517f),alpha=.35f*power)
        drawLine(white,Offset(154f,637f),Offset(420f,637f),4f,alpha=.27f*power)
        glow(Offset(225f,1078f),184f,Color(0xFFD2E4F1),.12f)
        glow(led,176f,Color(0xFFAFE0FF),.34f)
        scale(1f,.48f,led){
            glow(led,132f,white,.52f)
            glow(led,90f,white,.81f)
        }
        drawPath(strip,Color.White,alpha=power)
    }
}
