package com.daxiaamu.bambumonitor

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
@Composable internal fun PanelBack(label:String,modifier:Modifier=Modifier,enabled:Boolean=true,
                                   overlay:Boolean=false,onBack:()->Unit){
    // Keep the chevron on the title's optical margin. Fullscreen adds touch area on the right and bottom.
    val extra=if(overlay)4.dp else 0.dp
    IconButton(onClick=onBack,enabled=enabled,modifier=modifier.size(48.dp+extra)){
        val chevron=remember{Path().apply{moveTo(16.75f,4f);lineTo(6.75f,14f);lineTo(16.75f,24f)}}
        Canvas(Modifier.size(28.dp).offset(-extra/2,-extra/2).semantics{contentDescription=label}){
            val unit=size.minDimension/28f
            scale(unit,unit,androidx.compose.ui.geometry.Offset.Zero) {
                fun stroke(width:Float)=Stroke(width=width,cap=StrokeCap.Round,join=StrokeJoin.Round)
                if(overlay)drawPath(chevron,Color.Black.copy(.52f),style=stroke(5f))
                drawPath(chevron,if(enabled)White else Muted.copy(.5f),style=stroke(2.8f))
            }
        }
    }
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
                       enabled:Boolean=true,filled:Boolean=false,compact:Boolean=false,click:()->Unit){
    val tint=if(!enabled) Muted.copy(alpha=.6f) else if(filled) BG else color
    Row(modifier.heightIn(min=52.dp).clip(RoundedCornerShape(13.dp))
        .background(if(!enabled) Line else if(filled) color else color.copy(alpha=.12f))
        .clickable(enabled=enabled,onClick=click).padding(horizontal=6.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp,Alignment.CenterHorizontally)){
        Glyph(icon,tint,if(compact)19 else 23);Txt(text,if(compact)15 else 18,tint,true)
    }
}
