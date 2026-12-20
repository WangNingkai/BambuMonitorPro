package com.daxiaamu.bambumonitor

import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*

@Composable
internal fun MachineView(app:PanelApp,printer:Printer,r:Report,light:Boolean?,mod:Modifier){
    val rack=r.rack ?: printer.rack
    val kind=r.kind ?: printer.kind
    if(rack==null && kind?.aSeries!=true){
        PrinterArt(app.photo,r,light,mod)
        return
    }
    val mini=kind==PrinterKind.A1_MINI
    val id=when(rack){
        Rack.P3C -> R.drawable.p3c
        Rack.H3C -> R.drawable.h3c
        null -> if(mini) R.drawable.a1_mini else R.drawable.a1_combo
    }
    val photo=remember(id){BitmapFactory.decodeResource(app.resources,id).asImageBitmap()}
    val lite=if(mini)remember{BitmapFactory.decodeResource(app.resources,R.drawable.ams_lite).asImageBitmap()} else null
    val level=animateFloatAsState(if(light==true)1f else 0f,tween(240),label="照明")
    val model=rack?.model ?: kind?.title
    val reels=remember(r.slots,r.trayMask,rack){
        List(rack?.count ?: 4){i->
            val n=(rack?.base ?: 0)+i
            val s=r.slots.find{it.number==n}
            val color=s?.color?.toIntOrNull(16)?.let{Color(it or 0xff000000.toInt())}
            Reel(color,if(s!=null && !r.hasReel(n))0 else s?.remainingPercent,s?.transparent==true)
        }
    }
    Canvas(mod.semantics{
        contentDescription="$model 与 ${rack?.title ?: "AMS Lite"} 外观"
        stateDescription=when(light){true->"照明已开";false->"照明已关";null->"照明状态未知"}
    }){
        val w=if(rack==Rack.H3C)530f else if(rack!=null)470f else if(mini)390f else 1432f
        val h=if(rack==Rack.H3C)816f else if(rack!=null)788f else if(mini)280f else 1123f
        val k=minOf(size.height*.91f/h,(size.width-76.dp.toPx()).coerceAtLeast(size.width*.7f)/w)
        val foot=Offset(center.x-if(mini)16.dp.toPx() else 0f,center.y+h*k*.48f)
        drawRect(Brush.radialGradient(listOf(Color(0xFF738696),Color(0xFF344658),Color(0xFF16202D)),
            center=Offset(center.x,center.y*.88f),radius=size.height*.92f))
        scale(1f,.09f,foot){
            drawCircle(Brush.radialGradient(listOf(Color(0xDE00040A),Color.Transparent),foot,w*k*.7f),w*k*.7f,foot)
        }
        translate(foot.x-w*k/2,center.y-h*k/2){
            scale(k,k,Offset.Zero){
                if(rack!=null)translate(w/2-if(rack==Rack.H3C)517f else 520f,if(rack==Rack.H3C)-89f else -116f){
                    rackView(photo,rack,reels,level.value,r.tray)
                }else if(lite!=null)miniView(photo,lite,level.value,reels)
                else{
                    drawImage(photo,filterQuality=FilterQuality.High)
                    liteColors(photo,reels,1432f,1123f)
                    spot(Offset(414f,481f),Offset(425f,852f),level.value)
                }
            }
        }
    }
}

private data class Reel(val color:Color?,val percent:Int?,val transparent:Boolean)
private val litWindow=ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    2.8f,0f,0f,0f,-17f,0f,3f,0f,0f,-19f,0f,0f,3.25f,0f,-19f,0f,0f,0f,1f,0f)))

// Both 1040 px product photos have a white studio background. Trace the
// outer contour to preserve the silver frame without the background.
private val h3Body=Path().apply{
    moveTo(254f,418f);lineTo(259f,416f);lineTo(270f,301f)
    cubicTo(270f,275f,259f,265f,264f,218f)
    cubicTo(268f,159f,287f,139f,321f,129f)
    quadraticTo(383f,107f,425f,102f);lineTo(699f,89f)
    cubicTo(733f,89f,748f,118f,758f,160f)
    lineTo(763f,165f);lineTo(765f,199f)
    quadraticTo(765f,245f,750f,263f)
    quadraticTo(745f,275f,751f,300f)
    lineTo(775f,425f);lineTo(780f,426f);lineTo(781f,892f)
    lineTo(733f,895f);lineTo(723f,875f);lineTo(674f,877f);lineTo(664f,899f)
    lineTo(596f,904f);lineTo(253f,897f);close()
}
private val p3Body=Path().apply{
    moveTo(285f,455f);lineTo(290f,454f);lineTo(301f,332f)
    cubicTo(301f,303f,288f,288f,293f,245f)
    cubicTo(297f,183f,315f,167f,346f,153f)
    quadraticTo(404f,132f,446f,127f);lineTo(687f,116f)
    cubicTo(720f,118f,739f,151f,746f,194f)
    lineTo(751f,198f);lineTo(752f,216f);lineTo(750f,222f)
    quadraticTo(752f,279f,731f,305f)
    quadraticTo(722f,316f,729f,345f)
    lineTo(751f,461f);lineTo(755f,462f);lineTo(755f,892f)
    lineTo(706f,895f);lineTo(699f,880f);lineTo(660f,883f);lineTo(650f,897f)
    lineTo(577f,903f);lineTo(285f,897f);close()
}

private fun DrawScope.rackView(photo:ImageBitmap,rack:Rack,reels:List<Reel>,power:Float,active:Int?){
    val h=rack==Rack.H3C
    clipPath(if(h)h3Body else p3Body){
        drawImage(photo,filterQuality=FilterQuality.High)
        // Suppress the remainder of the studio strip along the top and right
        // shoulder before painting the reels, so even white filament stays clear.
        val top=if(h)89f else 116f
        val smoke=Color(0xff292d31)
        drawRect(Brush.verticalGradient(0f to smoke.copy(.90f),.22f to smoke.copy(.90f),
            .48f to smoke.copy(.68f),1f to smoke.copy(0f),startY=top,endY=top+90f),
            Offset(250f,top),Size(520f,90f))
        rackLid(rack,reels,active)
    }
    if(power<=0f)return
    // The lamp is behind the tool rack. Only the cavity below the docks
    // receives light. The door handle and the frame are outside the glass.
    val cavity=if(h)Rect(293f,570f,558f,866f) else Rect(317f,610f,553f,860f)
    val grip=if(h)Rect(544f,630f,559f,715f) else Rect(539f,646f,554f,734f)
    val plate=if(h)Rect(321f,726f,553f,742f) else Rect(353f,767f,547f,781f)
    val window=Path().apply{
        fillType=PathFillType.EvenOdd
        addRect(cavity)
        addRoundRect(RoundRect(grip,CornerRadius(4f)))
    }
    clipRect(cavity.left,cavity.top,cavity.right,cavity.bottom){
        clipPath(window){
            val canvas=drawContext.canvas
            canvas.saveLayer(cavity,Paint().apply{alpha=power})
            try{
                drawImage(photo,colorFilter=litWindow,filterQuality=FilterQuality.High)
                val spill=Offset(cavity.center.x,cavity.top+42)
                val radius=cavity.width*.86f
                drawCircle(Brush.radialGradient(listOf(Color(0x42E6F4FF),Color.Transparent),spill,radius),radius,spill)
                drawRect(Brush.horizontalGradient(listOf(Color(0x3AB3D7F7),Color(0x669AC5E3),Color(0x20B3D7F7)),
                    plate.left,plate.right),plate.topLeft,plate.size)
                drawLine(Color(0xA2CCEAFF),plate.bottomLeft,plate.bottomRight,1.5f)
                // The rack casts a short shadow, and the bed shades the lower compartment.
                drawRect(Brush.verticalGradient(0f to Color.Transparent,.10f to Color.White,
                    .54f to Color.White,.71f to Color.White.copy(.68f),1f to Color.Transparent,
                    startY=cavity.top,endY=cavity.bottom),cavity.topLeft,cavity.size,blendMode=BlendMode.DstIn)
            }finally{canvas.restore()}
        }
    }
}

// The reel axes run across the machine. In this three-quarter view the rear
// bank projects to the right under the roof, behind the curved front edge.
private fun DrawScope.rackLid(rack:Rack,reels:List<Reel>,active:Int?){
    val large=rack==Rack.H3C
    val x0=if(large)273f else 302f
    val y0=if(large)231f else 264f
    val pitch=if(large)59f else 63f
    val lid=Path().apply{
        if(large){
            moveTo(258f,239f);lineTo(264f,142f);lineTo(355f,112f);lineTo(431f,101f)
            lineTo(696f,89f);quadraticTo(738f,91f,749f,159f)
            lineTo(571f,222f)
            lineTo(486f,225f);quadraticTo(483f,219f,474f,221f)
            lineTo(346f,226f);quadraticTo(340f,226f,339f,235f)
        }else{
            moveTo(287f,271f);lineTo(294f,167f);lineTo(370f,139f);lineTo(448f,127f)
            lineTo(685f,116f);quadraticTo(728f,117f,738f,191f)
            lineTo(557f,257f)
            lineTo(499f,259f);quadraticTo(496f,254f,486f,255f)
            lineTo(355f,262f);quadraticTo(348f,262f,346f,268f)
        }
        close()
    }
    clipPath(lid){
        drawRect(Brush.verticalGradient(listOf(Color(0xFF494C50),Color(0xFF24282C),Color(0xFF101316)),
            y0-143f,y0))
        rack.rows.forEachIndexed{row,indices->
            val back=row==0
            val shift=if(back)116f else 0f
            val height=if(back)79f else 93f
            val gap=pitch*.26f
            for(i in indices){
                val base=x0+pitch*i*.5f+shift+gap*.5f
                val axle=y0-i*1.25f-if(back)46f else 0f
                val bed=Offset(base+6,axle-height*.20f)
                drawRoundRect(Color(0xff101316),bed,Size(pitch-gap-5,height*.32f),CornerRadius(4f))
                drawRoundRect(Brush.verticalGradient(listOf(Color(0xff191b1e),Color(0xff46494c),Color(0xff111315)),
                    bed.y,bed.y+8),bed,Size(pitch-gap-5,8f),CornerRadius(3f))
            }
            for(i in indices){
                val x=x0+pitch*i*.5f+shift+gap*.5f-2f
                val bottom=y0-i*1.25f-if(back)46f else 0f
                rackReel(reels[i],x,bottom,pitch-gap,height,back)
            }
        }
        drawPath(lid,Brush.verticalGradient(listOf(Color(0x17262B31),Color(0x09262B31),
            Color(0x3925292D)),y0-135f,y0))
        drawPath(lid,Color(0x873E4349),style=Stroke(6f))
    }
    if(active!=null && active in rack.base until rack.base+rack.count){
        val slot=active-rack.base
        drawCircle(Mint,3f,Offset((if(large)320f else 354f)+slot*27f,if(large)516f else 559f))
    }
}

// Project the round flanges and winding separately. The gap is measured
// between the outer faces of adjacent flanges, independent of stock level.
private fun DrawScope.rackReel(spool:Reel,x:Float,y:Float,width:Float,height:Float,back:Boolean){
    val side=height*.31f
    val right=x+width
    val cap=Size(side*2,height*2)
    val end=Offset(right,y-height)
    // Clear filament can be reported as transparent black. Many wound layers
    // scatter light, so use a milky base while preserving any coloured tint.
    val tint=spool.color?.let{rgb->
        if(!spool.transparent)rgb else {
            val chroma=maxOf(rgb.red,rgb.green,rgb.blue)-minOf(rgb.red,rgb.green,rgb.blue)
            lerp(Color(0xffe2e5df),rgb,.58f*chroma)
        }
    }
    if(spool.percent==0 || tint==null)return
    fun arc(at:Float,depth:Float,radius:Float=side)=Path().apply{
        moveTo(at,y)
        cubicTo(at,y-depth*.552f,at+radius*.448f,y-depth,at+radius,y-depth)
    }
    val edge=Brush.verticalGradient(listOf(Color(0xff6b6e72),Color(0xff505356),Color(0xff191b1d)),
        y-height,y)
    val disc=Brush.linearGradient(listOf(Color(0xff393c40),Color(0xff1b1e21),Color(0xff0e1012)),
        end,end+Offset(2*side,height))
    drawOval(Color(0xff111315),Offset(x,y-height),cap)
    drawPath(arc(x,height),edge,style=Stroke(2.2f))
    val depth=(height-5)*coilRadius(spool.percent ?: 100)
    val inset=side*(1-depth/height)
    val radius=side-inset
    val layer=arc(x+inset,depth,radius).apply{
        lineTo(right+side,y-depth-2)
        cubicTo(right+inset+radius*.448f,y-depth-2,right+inset,y-depth*.552f,right+inset,y)
        close()
    }
    val yarn=lerp(tint,Color(0xff34383b),if(back).2f else .09f)
    val bright=lerp(yarn,Color.White,.12f)
    val shade=Brush.verticalGradient(0f to lerp(yarn,Color.Black,.53f),.17f to yarn,
        .34f to bright,.49f to yarn,.83f to lerp(yarn,Color.Black,.24f),
        1f to lerp(yarn,Color.Black,.60f),startY=y-depth-2,endY=y)
    drawPath(layer,shade)
    clipPath(layer){
        // The fine strands follow the same curvature as the cylindrical roll.
        for(j in 1..26){
            val at=x+inset+width*j/27
            drawPath(arc(at,depth+1,radius),Color.Black.copy(if(j%4==0).19f else .12f),style=Stroke(.68f))
            drawPath(arc(at+.72f,depth+1,radius),Color.White.copy(if(spool.transparent).24f else .064f),style=Stroke(.52f))
        }
        drawPath(arc(x+inset+2,depth,radius),Color.Black.copy(.24f),style=Stroke(4f))
        drawPath(arc(right-1,depth+1),Color.Black.copy(.32f),style=Stroke(5f))
    }
    // End plate with a recessed hub and small moulded openings.
    drawOval(disc,end,cap)
    drawOval(Color(0xff101215),end,cap,style=Stroke(2f))
    drawPath(arc(right,height),edge,style=Stroke(1.9f))
    val center=Offset(right+side,y)
    scale(side/height,1f,center){
        drawCircle(Color(0xff0c0e10),height*.29f,center)
        drawCircle(Color(0xff4c4e51),height*.30f,center,style=Stroke(2f))
        drawCircle(Color(0x485d6063),height*.91f,center,style=Stroke(2f))
        repeat(12){
            rotate(it*15f+7f,center){
                val start=center-Offset(height*.83f,0f)
                val finish=center-Offset(height*.51f,0f)
                drawLine(Color(0x5653585a),start+Offset(0f,2f),finish+Offset(0f,2f),5f,StrokeCap.Round)
                drawLine(Color(0x98101214),start,finish,5f,StrokeCap.Round)
            }
        }
    }
}

private fun DrawScope.spot(head:Offset,bed:Offset,power:Float){
    if(power<=0f)return
    val radius=(bed.y-head.y)*.47f
    fun glow(point:Offset,r:Float)=drawCircle(Brush.radialGradient(listOf(Color(0xE5FFFDEB),Color.Transparent),point,r),r,point,alpha=power)
    glow(head,radius*.55f)
    scale(1.45f,.19f,bed){glow(bed,radius)}
}

private fun DrawScope.miniView(photo:ImageBitmap,lite:ImageBitmap,power:Float,reels:List<Reel>){
    repeat(4){i->
        val path=Path().apply{
            moveTo(76f+i*2f,68f)
            cubicTo(72f,2f-i*4,272f+i*12,0f,272f+i*16,94f)
        }
        drawPath(path,Color(0xff343943),style=Stroke(2.3f))
        drawPath(path,reels[i].color ?: Color(0xffb3bec8),style=Stroke(1f))
    }
    translate(-70f,15f){drawImage(photo,filterQuality=FilterQuality.High)}
    translate(113f,-23f){
        scale(.84f,.84f,Offset.Zero){
            drawImage(lite,filterQuality=FilterQuality.High)
            liteColors(lite,reels,480f,480f)
        }
    }
    spot(Offset(76f,144f),Offset(76f,226f),power)
}

// Preserve the photographed windings and flange shadows on the exposed rolls.
private fun DrawScope.liteColors(photo:ImageBitmap,reels:List<Reel>,w:Float,h:Float){
    val combo=w>500f
    val regions=if(combo)listOf(Rect(790f,588f,910f,915f),Rect(972f,588f,1098f,915f),
        Rect(965f,348f,1070f,391f),Rect(1149f,348f,1250f,391f))
        else listOf(Rect(134f,201f,171f,313f),Rect(202f,202f,234f,309f),
            Rect(212f,110f,237f,125f),Rect(278f,117f,296f,132f))
    regions.forEachIndexed{i,b->
        val c=reels[i].color ?: return@forEachIndexed
        val m=ColorMatrix()
        listOf(c.red,c.green,c.blue).forEachIndexed{j,v->
            val f=if(reels[i].percent==0).3f else (.14f+v)*(if(i<2)1.43f else 1f)
            m[j,0]=.26f*f;m[j,1]=.54f*f;m[j,2]=.2f*f
        }
        val mask=Path().apply{
            moveTo(b.right,b.top)
            cubicTo(b.right-b.width*.68f,b.top,b.right-b.width*.68f,b.bottom,b.right,b.bottom)
            lineTo(b.left+b.width*.44f,b.bottom)
            cubicTo(b.left-b.width*.23f,b.bottom,b.left-b.width*.23f,b.top,b.left+b.width*.44f,b.top)
            close()
        }
        clipPath(mask){drawImage(photo,dstSize=IntSize(w.toInt(),h.toInt()),colorFilter=ColorFilter.colorMatrix(m),filterQuality=FilterQuality.High)}
    }
}
