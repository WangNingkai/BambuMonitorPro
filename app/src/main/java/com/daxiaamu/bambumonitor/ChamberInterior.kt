package com.daxiaamu.bambumonitor

import android.graphics.*
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.cos
import kotlin.math.sin

// Registered to the 932 x 1350 product view. Draw the static interior once,
// then crossfade a single transparent layer with the lamp in PrinterArt.
internal object ChamberInterior {
    const val left=68
    const val top=688
    const val width=560
    const val height=566
    val image by lazy {
        val layer=Bitmap.createBitmap(width*2,height*2,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(layer)
        canvas.scale(2f,2f)
        canvas.translate(-left.toFloat(),-top.toFloat())
        InteriorPainter(canvas).paint()
        layer.asImageBitmap()
    }
}

private class InteriorPainter(private val canvas:Canvas) {
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG)
    private fun solid(rgb:Int):Paint=ink.apply{
        shader=null
        style=Paint.Style.FILL
        color=rgb or Color.BLACK
    }
    private fun ramp(x:Float,y:Float,u:Float,v:Float,vararg rgb:Int):Paint=solid(0).apply{
        shader=LinearGradient(x,y,u,v,IntArray(rgb.size){rgb[it] or Color.BLACK},null,Shader.TileMode.CLAMP)
    }
    private fun shadow(x:Float,y:Float,u:Float,v:Float,argb:Long):Paint=solid(0).apply{
        shader=LinearGradient(x,y,u,v,argb.toInt(),argb.toInt() and 0xffffff,Shader.TileMode.CLAMP)
    }
    private fun line(x:Float,y:Float,u:Float,v:Float,width:Float,rgb:Int,opacity:Int=255){
        val p=solid(rgb)
        p.strokeWidth=width
        p.alpha=opacity
        canvas.drawLine(x,y,u,v,p)
    }
    private fun shape(vararg xy:Int)=Path().apply{
        moveTo(xy[0].toFloat(),xy[1].toFloat())
        for(i in 2 until xy.size step 2)lineTo(xy[i].toFloat(),xy[i+1].toFloat())
        close()
    }
    private fun halo(x:Float,y:Float,rx:Float,ry:Float,argb:Long){
        canvas.save()
        canvas.translate(x,y)
        canvas.scale(rx,ry)
        val p=solid(0)
        p.shader=RadialGradient(0f,0f,1f,argb.toInt(),argb.toInt() and 0xffffff,Shader.TileMode.CLAMP)
        canvas.drawCircle(0f,0f,1f,p)
        canvas.restore()
    }
    fun paint(){
        walls()
        exhaustChute()
        blower()
        rails()
        buildPlate()
        // Fine diffuse grain on the moulded panels. Apply only where the layer
        // has coverage, so the glass and the product photograph stay untouched.
        val random=kotlin.random.Random(1024)
        val pixels=IntArray(64*64){
            if(random.nextBoolean())0x08e9f0fa else 0x12030811
        }
        val tile=Bitmap.createBitmap(pixels,64,64,Bitmap.Config.ARGB_8888)
        val finish=solid(0)
        finish.shader=BitmapShader(tile,Shader.TileMode.REPEAT,Shader.TileMode.REPEAT)
        finish.xfermode=PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        canvas.drawRect(69f,690f,626f,1253f,finish)
    }

    private fun walls(){
        // The back corner lines up with the rear left of the build plate.
        val left=shape(104,704,277,718,277,1069,104,1099)
        val back=shape(277,718,625,721,625,1078,277,1069)
        canvas.drawPath(left,ramp(192f,701f,248f,1090f,0x646e79,0x54606d,0x404b57,0x1e2730))
        canvas.save()
        canvas.clipPath(left)
        canvas.drawRect(104f,700f,153f,1098f,shadow(104f,0f,150f,0f,0xe109131c))
        canvas.drawRect(104f,700f,280f,764f,shadow(140f,705f,136f,762f,0xdb09141f))
        halo(132f,806f,57f,59f,0x95050d14)
        halo(204f,997f,129f,76f,0x8c020b11)
        canvas.restore()
        canvas.drawPath(back,ramp(316f,708f,468f,1100f,0x505b65,0x535f6c,0x424e5a,0x303942))
        canvas.save()
        canvas.clipPath(back)
        halo(359f,790f,255f,300f,0x4ecbdce9)
        halo(294f,982f,72f,221f,0x64081420)
        canvas.drawRect(277f,716f,307f,1074f,shadow(277f,0f,307f,0f,0xb90d1722))
        canvas.drawRect(273f,716f,628f,758f,shadow(0f,718f,0f,758f,0xb40b131d))
        canvas.drawRect(586f,720f,625f,1072f,shadow(625f,0f,586f,0f,0x840e1821))
        halo(485f,750f,100f,97f,0x68101b24)
        halo(451f,1080f,318f,65f,0xb0091016)
        canvas.restore()
        line(274f,718f,274f,1068f,3f,0xacbdc9,123)
        line(278f,718f,278f,1068f,4f,0x101922)
        line(281f,721f,281f,1068f,1.6f,0xa2b0bf,142)
        line(278f,719f,419f,719f,3f,0x9cabb6)
        line(285f,724f,415f,724f,3f,0x1c2732)
        // Recess below the raised bed.
        canvas.drawRect(115f,1138f,617f,1245f,ramp(0f,1138f,0f,1245f,0x10161d,0x25303b,0x191f27).apply{alpha=170})
        canvas.drawRect(115f,1138f,617f,1194f,shadow(0f,1140f,0f,1194f,0x8c040b10))
        halo(240f,1199f,173f,55f,0x26465e75)
        line(279f,1141f,279f,1218f,3f,0x131922)
        line(279f,1218f,128f,1241f,2f,0x3e4752)
        line(278f,1218f,614f,1224f,2f,0x0f171e)
    }

    private fun exhaustChute(){
        // Stepped waste chute and recessed rear Z column behind the toolhead.
        val chute=Path().apply{
            moveTo(370f,720f);lineTo(461f,720f);lineTo(461f,947f);lineTo(426f,947f)
            lineTo(426f,915f);cubicTo(423f,892f,370f,891f,370f,856f);close()
        }
        halo(439f,859f,69f,135f,0x87152230)
        canvas.save()
        canvas.translate(4f,5f)
        canvas.drawPath(chute,solid(0x18212c).apply{alpha=63})
        canvas.restore()
        canvas.drawPath(chute,ramp(392f,727f,407f,932f,0x394856,0x52616d,0x34414e,0x242e38))
        canvas.drawPath(chute,ramp(369f,725f,463f,725f,0xa5b4bf,0x64717d,0x4f5d68,0x17222e).apply{
            alpha=164;style=Paint.Style.STROKE;strokeWidth=2.8f
        })
        canvas.drawRect(374f,723f,402f,747f,ramp(375f,724f,401f,750f,0xb7bec2,0x7b858d))
        canvas.drawRect(428f,911f,459f,945f,ramp(429f,0f,462f,0f,0x34404b,0x1e2832))
        canvas.drawRoundRect(510f,720f,579f,1077f,6f,6f,ramp(510f,0f,579f,0f,0x303b46,0x0c1218,0x151e28))
        line(509f,726f,509f,1071f,3f,0x8a97a3)
        line(514f,725f,514f,1074f,3f,0x111820)
        line(580f,724f,580f,1074f,2f,0x6d7780)
        line(535f,728f,535f,1074f,2f,0x52606a)
        // Keep the small nozzle silhouette in the foreground.
        canvas.drawPath(shape(432,716,465,716,457,731,449,738,439,733),ramp(432f,716f,460f,727f,0x1c2227,0x434a4e,0x13181c))
    }

    private fun blower(){
        // The P1S auxiliary fan is on the left wall. The outlet flares
        // upwards under the LED, with a narrow slot above the scroll.
        halo(232f,951f,91f,109f,0xab090e15)
        val body=Path().apply{
            moveTo(157f,808f);lineTo(202f,803f)
            cubicTo(201f,764f,167f,755f,160f,720f)
            quadTo(156f,703f,169f,700f)
            lineTo(270f,690f);quadTo(281f,692f,274f,712f)
            cubicTo(262f,744f,264f,760f,264f,792f)
            lineTo(264f,969f);quadTo(264f,981f,256f,983f)
            lineTo(165f,1001f);quadTo(147f,1005f,147f,986f)
            lineTo(147f,824f);quadTo(147f,811f,157f,808f);close()
        }
        canvas.save()
        canvas.translate(5f,10f)
        canvas.drawPath(body,solid(0x0b121a).apply{alpha=142})
        canvas.restore()
        canvas.drawPath(shape(128,801,152,804,169,811,166,1001,137,992,128,983),
            ramp(127f,824f,160f,824f,0x101821,0x293440,0x46505a))
        canvas.drawPath(shape(128,803,185,793,202,803,154,815),
            ramp(145f,793f,165f,815f,0x81909e,0x414e5d))
        canvas.drawPath(body,ramp(172f,714f,233f,1002f,0x657481,0x36424d,0x313c46,0x212b35))
        canvas.drawPath(body,ramp(150f,688f,266f,1002f,0x94a0ab,0x657280,0x121b23).apply{
            style=Paint.Style.STROKE;strokeWidth=2.8f
        })
        canvas.save()
        canvas.clipPath(body)
        halo(193f,714f,94f,72f,0x7cc4d3e1)
        halo(174f,838f,70f,108f,0x443f5668)
        canvas.restore()
        line(162f,715f,273f,702f,11f,0x121c23)
        line(163f,722f,272f,709f,2.3f,0xb3bdc8)
        line(154f,819f,154f,990f,2f,0x82919c,98)
        // Oblique, recessed impeller. Keep the hub and blades distinct
        // when the entire printer is only a few hundred pixels high.
        canvas.save()
        canvas.translate(210f,895f)
        canvas.skew(0f,-.14f)
        canvas.scale(.605f,1f)
        disc(69f,ramp(-42f,-62f,31f,54f,0x1b242e,0x677784,0xb8c6cc))
        disc(65f,solid(0x0d131a))
        disc(60f,ramp(-31f,-43f,54f,46f,0x080f15,0x212c35,0x0c1117))
        repeat(40){i->
            val a=i*Math.PI/20
            val x=cos(a).toFloat();val y=sin(a).toFloat()
            line(x*48f,y*48f,x*59f-y*5f,y*59f+x*5f,3.6f,0x040a10)
            line(x*50f,y*50f,x*59f-y*4f,y*59f+x*4f,1.8f,0x92a0ab,if(y>0)158 else 89)
        }
        repeat(5){
            line(0f,-32f,-13f,-51f,7f,0x0d131a)
            line(3f,-32f,-10f,-51f,1.6f,0x78828a)
            canvas.rotate(72f)
        }
        canvas.translate(-4f,1f)
        disc(38f,ramp(-23f,-25f,37f,14f,0x151e28,0x52616c,0x151d25))
        disc(33f,ramp(-22f,-30f,28f,20f,0x98a7b2,0x586672,0x3b464f))
        disc(30f,ramp(-25f,-16f,18f,31f,0x53606b,0x323e49))
        disc(2.6f,solid(0x939da4))
        canvas.restore()
    }

    private fun disc(radius:Float,p:Paint)=canvas.drawCircle(0f,0f,radius,p)
    private fun rails(){
        // The two visible lead screws pass behind the bed fascia.
        for((x,y) in listOf(103f to 774f,561f to 733f)){
            val low=if(x<200f)1096f else 1071f
            for((start,end) in listOf(y to low,1144f to 1249f)){
                val dim=if(start>1100f)90 else 232
                canvas.drawRect(x-7f,start,x+7f,end,ramp(x-7f,0f,x+7f,0f,
                    0x212c35,0x75838e,0xd5dcd9,0x586771,0x212a32).apply{alpha=dim})
                var z=start+3
                while(z<end){
                    line(x-6f,z,x+6f,z-2f,1.9f,0x121b22,dim*3/4)
                    z+=5f
                }
                val guide=x+17
                canvas.drawRect(guide-4f,start,guide+4f,end,ramp(guide-4f,0f,guide+4f,0f,
                    0x161f26,0x9dabb3,0x48525e,0x0c131c).apply{alpha=dim})
            }
        }
        canvas.drawPath(shape(78,764,114,757,144,765,144,772,108,784,78,780),
            ramp(79f,762f,81f,782f,0x8895a0,0x34424e,0x17212c))
        line(80f,765f,112f,769f,2f,0xced7dc)
        canvas.drawOval(95f,762f,113f,768f,solid(0xc1cad0))
    }

    private fun buildPlate(){
        val plate=shape(122,1094,277,1068,624,1074,624,1101,588,1106)
        canvas.drawPath(plate,ramp(240f,1062f,237f,1106f,0x292923,0x7a745e,0x99937d,0x625f55))
        canvas.save()
        canvas.clipPath(plate)
        halo(241f,1084f,219f,29f,0x8be5e8df)
        halo(569f,1084f,129f,33f,0x75191714)
        val noise=kotlin.random.Random(154)
        repeat(1600){
            val x=noise.nextInt(126,624).toFloat()
            val y=noise.nextInt(1068,1106).toFloat()
            line(x,y,x+noise.nextInt(1,5),y,1f,if(it%2==0)0xffffff else 0x070c10,31)
        }
        canvas.restore()
        line(125f,1095f,589f,1106f,3.5f,0xf0f5f8)
        line(128f,1098f,588f,1109f,2f,0x424649)
        line(129f,1093f,275f,1069f,2.5f,0xccd9e4)
    }
}
