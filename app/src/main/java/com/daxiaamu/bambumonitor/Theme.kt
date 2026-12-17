package com.daxiaamu.bambumonitor

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

val BG=Color(0xFF11161F)
val SurfaceColor=Color(0xFF242D3A)
val Line=Color(0xFF3A4657)
val White=Color(0xFFF3F7F9)
val Muted=Color(0xFFBFCCDA)
val Mint=Color(0xFFC0F74E)
val Amber=Color(0xFFFFBD76)
val Blue=Color(0xFF80BCFF)
val Red=Color(0xFFFF8989)
val PanelColors=darkColorScheme(primary=Mint,onPrimary=BG,surface=SurfaceColor,background=BG,onSurface=White,
    surfaceContainerHigh=SurfaceColor,secondaryContainer=Color(0xFF3F5227),onSecondaryContainer=Mint,outline=Line,onBackground=White)

@Composable fun Txt(text:String,size:Int=14,color:Color=White,bold:Boolean=false,modifier:Modifier=Modifier,lines:Int=1){
    Text(text,modifier,color,fontSize=size.sp,lineHeight=(size*1.35).sp,
        fontWeight=if(bold) FontWeight.Bold else FontWeight.Normal,maxLines=lines,overflow=TextOverflow.Ellipsis)
}
@Composable fun Glyph(icon:ImageVector,tint:Color=Mint,size:Int=22,desc:String?=null){
    Icon(icon,desc,Modifier.size(size.dp),tint=tint)
}
@Composable fun Tile(modifier:Modifier=Modifier,compact:Boolean=false,content:@Composable ColumnScope.()->Unit){
    Column(modifier.clip(RoundedCornerShape(19.dp)).background(SurfaceColor).padding(if(compact) 12.dp else 16.dp),
        verticalArrangement=Arrangement.spacedBy(if(compact) 5.dp else 10.dp),content=content)
}
@Composable fun Pill(text:String,color:Color=Mint){
    Row(Modifier.background(color.copy(alpha=.11f),CircleShape).padding(horizontal=10.dp,vertical=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Box(Modifier.size(6.dp).background(color,CircleShape));Txt(text,12,color,true)
    }
}
@Composable fun Action(text:String,icon:ImageVector,modifier:Modifier=Modifier,color:Color=Mint,
                       enabled:Boolean=true,filled:Boolean=false,click:()->Unit){
    val tint=if(!enabled) Muted.copy(alpha=.6f) else if(filled) BG else color
    Row(modifier.heightIn(min=52.dp).clip(RoundedCornerShape(13.dp))
        .background(if(!enabled) Line else if(filled) color else color.copy(alpha=.12f))
        .clickable(enabled=enabled,onClick=click).padding(horizontal=6.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp,Alignment.CenterHorizontally)){
        Glyph(icon,tint,23);Txt(text,18,tint,true)
    }
}

@Composable fun Machine(modifier:Modifier){
    Canvas(modifier.aspectRatio(1f)){
        scale(size.width/160f,size.height/160f,pivot=Offset.Zero) {
            fun c(v:Long)=Color(v)
            fun poly(color:Color,vararg xy:Int){
                val path=Path().apply{moveTo(xy[0].toFloat(),xy[1].toFloat())
                    for(i in 2 until xy.size step 2)lineTo(xy[i].toFloat(),xy[i+1].toFloat())
                    close()}
                drawPath(path,color)
            }
            fun line(col:Color,x:Int,y:Int,xx:Int,yy:Int,width:Float=1f){
                drawLine(col,Offset(x.toFloat(),y.toFloat()),Offset(xx.toFloat(),yy.toFloat()),width)
            }
            drawCircle(Brush.radialGradient(listOf(Mint.copy(.18f),Color.Transparent),Offset(85f,85f),78f),78f,Offset(85f,85f))
            drawOval(c(0x65000000),Offset(10f,128f),Size(141f,19f))
            poly(c(0xFF111719),20,30,116,34,116,145,20,136)
            poly(c(0xFF3C484D),116,34,145,19,145,128,116,145)
            poly(c(0xFF647174),20,30,51,16,145,19,116,34)
            poly(c(0xFF17262A),28,28,53,18,135,20,113,31)
            poly(c(0xFF273338),40,27,59,20,126,21,110,29)
            poly(c(0xFF202A2E),119,39,142,26,142,125,119,138)
            for(i in 0..7) line(c(0xFF494F52),122,113+i*2,139,104+i*2)
            poly(c(0xFF49575D),20,30,116,34,116,52,20,47)
            poly(c(0xFF1A2124),22,31,114,35,114,50,22,46)
            poly(c(0xFF38474A),22,48,114,53,114,141,22,133)
            poly(c(0xFF0B1417),25,51,111,55,111,138,25,130)
            poly(c(0xFF1D353A),31,56,105,59,105,127,31,121)
            poly(c(0xFF122325),36,60,100,63,100,115,36,111)
            line(c(0xFFA3BEC0),36,62,36,116,2f)
            line(c(0xFF88A8A9),99,64,99,120,2f)
            line(c(0xFF637F83),32,70,104,73,4f)
            line(c(0xFFC6E9E7),32,68,104,71)
            poly(c(0xFF060C0D),32,107,93,111,105,121,41,116)
            poly(c(0xFF617479),31,104,91,107,105,117,42,112)
            for(i in 0..5)line(c(0xFF96ACAC),34+i*10,104,44+i*10,112+i)
            poly(c(0xFF131C20),58,60,82,61,82,80,58,79)
            poly(c(0xFFA5B1B6),60,61,80,62,80,77,60,76)
            drawCircle(c(0xFF283237),6f,Offset(70f,69f))
            drawCircle(c(0xFF455257),3f,Offset(70f,69f))
            poly(Amber,67,79,73,79,70,84)
            for(i in 0..22){
                val r=12f+4f*kotlin.math.cos(i*.22f)
                drawOval(if(i%2==0) c(0xFF78EAB9) else c(0xFF33B885),Offset(70-r,104-i*.85f),Size(r*2,7f))
            }
            drawOval(c(0xFF107659),Offset(59f,86f),Size(22f,4f))
            poly(c(0x18D5FFFF),28,54,71,56,42,129,28,128)
            poly(c(0x0DE9FFFF),75,56,85,57,56,130,46,129)
            line(c(0xFFC9F8E9),30,54,104,58,1.5f)
            line(c(0xFF9CA6A8),20,30,116,34)
            line(c(0xFF728186),116,34,145,19)
            poly(c(0xFF080E10),16,38,54,39,54,57,16,56)
            poly(c(0xFF50787A),19,41,39,42,39,53,19,52)
            line(Mint,21,44,37,45);line(White,21,47,29,47)
            drawCircle(c(0xFF414D50),5f,Offset(46f,48f))
            drawCircle(c(0xFF96A5A6),2f,Offset(46f,48f))
            line(White,91,44,105,45,1.7f)
            line(c(0xFF101518),108,88,108,100,5f)
        }
    }
}
