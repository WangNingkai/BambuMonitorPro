package com.daxiaamu.bambumonitor

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val card=RoundedCornerShape(17.dp)
private val clockFormat=DateTimeFormatter.ofPattern("HH:mm")


@Composable fun SideRail(tab:Int,go:(Int)->Unit){
    BoxWithConstraints(Modifier.fillMaxHeight().background(Color(0xFF202835))){
        val big=maxHeight>=490.dp
        val pages=listOf(Triple(0,"首页",Icons.Rounded.Home),Triple(4,"耗材",Icons.Rounded.Album),
            Triple(5,"设备",Icons.Rounded.Tune),Triple(6,"文件",Icons.Rounded.Folder),Triple(2,"米家",Icons.Rounded.Devices),Triple(3,"设置",Icons.Rounded.Settings))
        Column(Modifier.width(if(big)92.dp else if(maxHeight<380.dp)62.dp else 72.dp)
            .verticalScroll(rememberScrollState()).height(maxHeight.coerceAtLeast(320.dp))){
            pages.forEach{(index,label,icon)->
                val selected=tab==index
                val tint=if(selected) Mint else White
                Box(Modifier.fillMaxWidth().weight(1f).clickable{go(index)},contentAlignment=Alignment.Center){
                    if(selected) Box(Modifier.align(Alignment.CenterStart).fillMaxHeight(.55f).width(4.dp).background(Mint,CircleShape))
                    Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
                        Glyph(icon,tint,if(big)38 else 28)
                        Txt(label,if(big)21 else 16,tint,true)
                    }
                }
            }
        }
    }
}

@Composable fun StatusLine(tab:Int,r:Report,online:Boolean,demo:Boolean,sensor:String,go:(Int)->Unit,send:(String,String)->Unit,fans:()->Unit,exit:()->Unit){
    val time by produceState(LocalTime.now().format(clockFormat)){
        while(true){delay(60000-System.currentTimeMillis()%60000);value=LocalTime.now().format(clockFormat)}
    }
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val wide=maxWidth>=685.dp
        val title=when(tab){4->"AMS 耗材";5->"设备控制";6->"机内文件";2->"智能设备";3->"面板设置";else->"P1S"}
        Row(Modifier.fillMaxWidth().height(if(wide) 49.dp else 44.dp).padding(horizontal=14.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Txt(title,21,White,true)
            if(wide || tab==0){
                Box(Modifier.size(9.dp).background(if(online)Mint else Muted,CircleShape))
                Txt(if(online)r.status else "未连接",17,if(online)Mint else Muted,true)
            }
            Spacer(Modifier.weight(1f))
            if(demo) Txt("退出演示",17,Amber,true,Modifier.clickable(onClick=exit).padding(7.dp))
            else if(sensor.isNotBlank())Txt(sensor,16,if(sensor=="有人")Mint else Muted,modifier=Modifier.widthIn(max=130.dp))
            if(tab==5){
                Row(Modifier.clip(CircleShape).background(Blue.copy(.13f)).clickable(onClick=fans)
                    .padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    Glyph(Icons.Rounded.Air,Blue,23)
                    Txt("风扇",17,Blue,true)
                }
                ChamberSwitch(r,online,send)
            }
            IconButton(onClick={go(1)}){Glyph(Icons.Rounded.Videocam,White,27,"实时画面")}
            if(online && tab!=5){
                Glyph(Icons.Rounded.Wifi,White,22)
                if(wide && r.wifi.isNotBlank())Txt(r.wifi,16,Muted)
            }
            Txt(time,21,White,true)
        }
    }
}

// Each pane scrolls independently, including when the keyboard reduces the usable height.
@Composable fun SplitPage(first:@Composable ()->Unit,second:@Composable ()->Unit){
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=12.dp)){
        if(maxWidth>=565.dp){
            Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                listOf(first,second).forEach { content->
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom=20.dp),
                        verticalArrangement=Arrangement.spacedBy(10.dp)){content()}
                }
            }
        } else Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom=20.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){first();second()}
    }
}


@Composable fun Dashboard(app:PanelApp,r:Report,online:Boolean,message:String,demo:Boolean,
                          mock:MutableMap<String,Boolean>,send:(String,String)->Unit,go:(Int)->Unit,preview:()->Unit){
    val cfg by app.config.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=10.dp).padding(bottom=10.dp)){
        val compact=maxHeight<335.dp
        val tall=maxHeight>=455.dp
        val gap=if(compact) 8.dp else 10.dp
        val stacked=maxWidth<530.dp
        val bodyHeight=if(stacked) 350.dp else maxHeight.coerceAtLeast(300.dp)
        val h=when{tall->112.dp;compact->74.dp;else->86.dp}
        @Composable fun Task(mod:Modifier){
            Column(mod,verticalArrangement=Arrangement.spacedBy(gap)){
                JobPanel(r,online,message,cfg.printer.ready,Modifier.weight(1f),send,{go(3)},preview,{go(6)})
                Row(Modifier.fillMaxWidth().height(h),horizontalArrangement=Arrangement.spacedBy(gap)){
                    @Composable fun RowScope.shortcut(label:String,text:String,glyph:ImageVector,tint:Color,dest:Int){
                        Column(Modifier.weight(1f).fillMaxHeight().clip(card).background(SurfaceColor).clickable{go(dest)},
                            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                                Glyph(glyph,tint,if(tall)28 else 20);Txt(label,if(tall)21 else 16,Muted,true)
                            }
                            Txt(text,if(tall)32 else if(compact)22 else 25,White,true)
                        }
                    }
                    shortcut("喷嘴",(r.nozzle?.roundToInt()?.toString()?:"–")+"°",Icons.Rounded.Thermostat,Amber,5)
                    shortcut("热床",(r.bed?.roundToInt()?.toString()?:"–")+"°",Icons.Rounded.Layers,Blue,5)
                    shortcut("AMS",r.current?:"–",Icons.Rounded.Album,Mint,4)
                }
            }
        }
        @Composable fun Monitor(mod:Modifier){
            Column(mod,verticalArrangement=Arrangement.spacedBy(gap)){
                CameraPanel(app,r,online,demo,false,Modifier.weight(1f).fillMaxWidth(),send,go)
                DeviceStrip(app,demo,mock,h){go(2)}
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())){
            if(stacked){
                Task(Modifier.fillMaxWidth().height(bodyHeight))
                Spacer(Modifier.height(gap))
                Monitor(Modifier.fillMaxWidth().height(bodyHeight))
            }else Row(Modifier.fillMaxWidth().height(bodyHeight),horizontalArrangement=Arrangement.spacedBy(gap)){
                Task(Modifier.weight(.54f).fillMaxHeight())
                Monitor(Modifier.weight(.46f).fillMaxHeight())
            }
        }
    }
}

@Composable private fun JobPanel(r:Report,online:Boolean,message:String,ready:Boolean,mod:Modifier,
                                  send:(String,String)->Unit,settings:()->Unit,preview:()->Unit,files:()->Unit) {
    var detail by remember{mutableStateOf(false)}
    val name=r.name.ifBlank{if(r.printing)"当前任务" else "暂无打印任务"}
    val left=r.left
    val remaining=when{left==null->"–";left<60->"$left 分";else->"${left/60}h ${left%60}m"}
    val finish=if(left==null || r.state=="PAUSE")"–" else LocalTime.now().plusMinutes(left.toLong()).format(clockFormat)
    BoxWithConstraints(mod.fillMaxWidth().clip(card).background(Brush.linearGradient(listOf(Color(0xFF303C4C),SurfaceColor)))){
        val tight=maxHeight<230.dp || maxWidth<335.dp
        val tall=maxHeight>=335.dp
        val pad=if(tight)11.dp else if(tall)24.dp else 15.dp
        val body=maxHeight-pad*2
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).heightIn(min=body),
            verticalArrangement=Arrangement.SpaceBetween){
            if(online){
                Row(Modifier.fillMaxWidth().clickable{detail=true}.heightIn(min=if(tall)58.dp else 36.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Txt(if(r.error==0L)name else "打印错误  0x${r.error.toString(16)}",if(tall)27 else if(tight)18 else 21,
                        if(r.error==0L)White else Red,true,Modifier.weight(1f))
                    Glyph(Icons.Rounded.ChevronRight,Muted,29)
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Txt((r.progress?.toString()?:"–")+"%",if(tall)62 else if(tight)34 else 41,Mint,true,Modifier.weight(1f))
                    Txt("剩余  ",if(tall)23 else 17,Muted)
                    Txt(remaining,if(tall)34 else if(tight)22 else 26,White,true)
                }
                LinearProgressIndicator(progress={(r.progress?:0)/100f},
                    modifier=Modifier.fillMaxWidth().height(if(tall)14.dp else 10.dp).clip(CircleShape),
                    color=Mint,trackColor=Color(0xFF607085),gapSize=0.dp,drawStopIndicator={})
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                    Txt("完成  $finish",if(tall)24 else if(tight)17 else 19,White,true)
                    Txt("${r.layer?:"–"} / ${r.layers?:"–"} 层",if(tall)23 else if(tight)16 else 18,Muted,true)
                }
                if(r.state in listOf("IDLE","FINISH"))Action("选择文件打印",Icons.Rounded.Folder,Modifier.fillMaxWidth(),filled=true,click=files)
                else PrintControls(r,send)
            }else{
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Glyph(Icons.Rounded.Wifi,Mint,if(tall)38 else 28)
                    Txt("局域网打印机",if(tall)26 else 18,Muted,true)
                }
                Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Txt(if(ready)message else "连接拓竹 P1S",if(tall)38 else if(tight)25 else 30,White,true,lines=2)
                    Txt(if(ready)"检查打印机和网络，将自动重试" else "可自动查找，备好 8 位访问码",if(tall)23 else 17,Muted,lines=2)
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Action(if(ready)"检查设置" else "连接打印机",Icons.Rounded.Wifi,Modifier.weight(1.2f),filled=true,click=settings)
                    Action("查看演示",Icons.Rounded.PlayArrow,Modifier.weight(1f),White,click=preview)
                }
            }
        }
    }
    if(detail) Sheet("打印任务",{detail=false}){
        Txt(name,22,White,true,lines=5)
        Txt("当前层  ${r.layer?:"–"} / ${r.layers?:"–"}",20)
        Txt("剩余  $remaining    预计完成  $finish",19,lines=2)
        if(r.error!=0L)Txt("错误码  0x${r.error.toString(16)}",19,Red)
    }
}

@Composable fun CameraPanel(app:PanelApp,r:Report,online:Boolean,demo:Boolean,full:Boolean,mod:Modifier,
                           send:(String,String)->Unit,go:(Int)->Unit){
    val frame by app.bambu.frame.collectAsState()
    val cfg by app.config.collectAsState()
    val bitmap=frame.bitmap.takeUnless{demo}
    val expand={go(if(full)0 else 1)}
    BoxWithConstraints(mod.clip(if(full) RectangleShape else card).background(Color(0xFF10171C))
        .clickable(onClick=expand),contentAlignment=Alignment.Center){
        if(bitmap!=null) Image(bitmap.asImageBitmap(),"P1S 机内画面",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else {
            Canvas(Modifier.fillMaxSize()){
                drawRect(Brush.radialGradient(listOf(Color(0xFF3B4858),Color(0xFF141B25)),radius=size.maxDimension*.64f))
                val step=22.dp.toPx()
                val line=Color.White.copy(.034f)
                for(i in 1..(size.width/step).toInt())drawLine(line,Offset(i*step,0f),Offset(i*step,size.height))
                for(i in 1..(size.height/step).toInt())drawLine(line,Offset(0f,i*step),Offset(size.width,i*step))
            }
            PrinterArt(r,Modifier.size(minOf(maxHeight*.97f,maxWidth*.86f)))
            if(!demo && cfg.printer.ready) Txt(frame.note,17,White,true,
                Modifier.align(Alignment.BottomCenter).padding(bottom=10.dp).background(BG.copy(.86f),CircleShape)
                    .padding(horizontal=10.dp,vertical=6.dp))
        }
        Row(Modifier.align(Alignment.TopStart).padding(10.dp).background(BG.copy(.78f),CircleShape)
            .padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Glyph(Icons.Rounded.Videocam,if(bitmap!=null)Mint else Muted,17)
            Txt(when{demo->"模拟预览";bitmap!=null->"机内实况";else->"机内相机"},16,White,true)
        }
        fun chip()=Modifier.background(BG.copy(.8f),CircleShape).size(50.dp)
        IconButton(onClick=expand,modifier=Modifier.align(Alignment.TopEnd).padding(8.dp).then(chip())){
            Glyph(if(full)Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,White,24,if(full)"返回工作台" else "放大画面")
        }
        if(online) ChamberSwitch(r,true,send,Modifier.align(Alignment.BottomEnd).padding(7.dp)
            .background(BG.copy(.88f),CircleShape).padding(horizontal=9.dp))
        if(full && !online && !cfg.printer.ready)
            Action("连接打印机",Icons.Rounded.Wifi,Modifier.align(Alignment.BottomCenter).padding(12.dp),filled=true){go(3)}
    }
}
private fun Spool?.tint()=runCatching{Color(android.graphics.Color.parseColor("#"+this?.color))}.getOrDefault(Color(0xFF536174))

@Composable fun PrinterArt(r:Report,mod:Modifier){
    val base=(r.tray?.takeIf{it in 0..15}?:0)/4*4
    Box(mod){
        Machine(Modifier.align(Alignment.BottomCenter).fillMaxWidth(.84f))
        Canvas(Modifier.fillMaxSize()){
            val u=size.width/160
            fun point(x:Float,y:Float)=Offset(x*u,y*u)
            fun path(col:Color,vararg xy:Int){
                drawPath(Path().apply{
                    moveTo(xy[0]*u,xy[1]*u)
                    for(i in 2 until xy.size step 2)lineTo(xy[i]*u,xy[i+1]*u)
                    close()
                },col)
            }
            drawOval(Brush.radialGradient(listOf(Blue.copy(.3f),Color.Transparent),point(80f,145f),60*u),
                point(13f,137f),androidx.compose.ui.geometry.Size(134*u,16*u))
            path(Color(0xFF0D141D),39,18,55,6,120,9,129,16,129,38,111,49,39,46)
            path(Color(0xFF33414C),111,23,129,16,129,38,111,49)
            for(i in 0..3) {
                val x=46f+i*17
                val y=15f+i*.65f
                val col=r.slots.find{it.number==base+i}.tint()
                val dim=androidx.compose.ui.geometry.Size(16*u,27*u)
                drawOval(Color(0xFF0B1015),point(x-3,y),dim)
                drawRoundRect(Brush.verticalGradient(listOf(col.copy(.55f),col,col.copy(.56f),col),y*u,(y+25)*u),
                    point(x,y),androidx.compose.ui.geometry.Size(13*u,25*u),androidx.compose.ui.geometry.CornerRadius(4*u))
                repeat(5){j->drawLine(Color.White.copy(.25f),point(x+2+j*2,y+5),point(x+2+j*2,y+20),.32f*u)}
            }
            path(Color(0x4A92AAC0),39,18,55,6,120,9,129,16,111,23,39,20)
            path(Color(0x47394350),39,18,111,21,111,49,39,46)
            path(Color(0xFF29313C),39,39,111,42,111,49,39,46)
            drawLine(Color(0xFFB6CADA),point(39f,18f),point(111f,21f),u)
            drawLine(Color(0xFFA2B4BF),point(111f,21f),point(129f,16f),u)
            drawLine(Color(0xFF8595A4),point(111f,21f),point(111f,48f),u)
        }
    }
}

@Composable fun DeviceStrip(app:PanelApp,demo:Boolean,mock:MutableMap<String,Boolean>,height:Dp,open:()->Unit){
    val cfg by app.config.collectAsState()
    val readings by app.readings.collectAsState()
    val list=if(demo)remember{listOf(Device(name="工作灯",rule=Rule.FACE),Device(name="排风扇",rule=Rule.AMS))} else cfg.devices
    if(list.isEmpty()){
        Action("添加智能设备",Icons.Rounded.Add,Modifier.fillMaxWidth().height(height),click=open)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)){
        val width=if(list.size==1)maxWidth else (maxWidth-8.dp)/2
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            list.forEach{d->
                val state=if(demo)Reading(mock[d.name],note="") else readings[d.key]?:Reading()
                val tint=if(state.on!=true)Muted else if(d.rule==Rule.FACE)Amber else Mint
                val on=state.on
                Column(Modifier.width(width).fillMaxHeight().clip(card)
                    .background(if(on==true)tint.copy(.15f) else SurfaceColor)
                    .clickable(enabled=!state.busy){
                        when {
                            on==null -> open()
                            demo -> mock[d.name]=!on
                            else -> app.sync(d,!on)
                        }
                    }.padding(horizontal=12.dp),verticalArrangement=Arrangement.Center){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Glyph(icon(d),tint,if(height>95.dp)33 else 25)
                        Spacer(Modifier.weight(1f))
                        Txt(when{state.busy->"同步中";on==null->"检查";on->"已开";else->"已关"},
                            if(height>95.dp)21 else 16,tint,true)
                    }
                    Txt(d.name,if(height>95.dp)24 else 19,White,true)
                }
            }
        }
    }
}

@Composable internal fun SpoolPage(r:Report,block:String?,choose:(Int)->Unit){
    val units=r.slots.map{it.number/4}.distinct().ifEmpty{listOf(0)}
    var current by remember(r.tray,units){mutableIntStateOf(units.firstOrNull{it==(r.tray?:0)/4}?:units.first())}
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=12.dp).padding(bottom=12.dp)){
        val tall=maxHeight>450.dp
        val h=maxHeight.coerceAtLeast(282.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).height(h),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            Row(Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                repeat(4){i->
                    val n=current*4+i
                    val data=r.slots.find{it.number==n}
                    val active=n==r.tray
                    val tint=data.tint()
                    val missing=!r.present(n)
                    Column(Modifier.weight(1f).fillMaxHeight().clip(card)
                        .background(if(active)Color(0xFF2F4033) else SurfaceColor)
                        .border(2.dp,if(active)Mint else Color.Transparent,card)
                        .clickable(enabled=!missing || active){choose(if(active)255 else n)}.padding(10.dp),
                        verticalArrangement=Arrangement.spacedBy(5.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Txt("${'A'+current}${i+1}",if(tall)26 else 19,if(active)Mint else White,true)
                            Spacer(Modifier.weight(1f))
                            if(active)Txt("使用中",if(tall)22 else 16,Mint,true)
                        }
                        Canvas(Modifier.weight(1f).fillMaxWidth()){
                            val radius=size.minDimension*.46f
                            drawCircle(Color(0xFF10141C),radius*1.08f)
                            drawCircle(Brush.linearGradient(listOf(tint,White.copy(.65f),tint)),radius)
                            drawCircle(tint,radius*.92f)
                            repeat(12){j-> drawCircle(Color.Black.copy(.14f),radius*(.43f+.04f*j),
                                style=androidx.compose.ui.graphics.drawscope.Stroke(width=radius*.016f))}
                            drawCircle(Color(0xFF384453),radius*.4f)
                            drawCircle(BG,radius*.3f)
                        }
                        Txt(if(missing)"未识别" else data!!.type,if(tall)27 else 20,White,true,lines=2)
                        Txt(if(!missing && data!=null && data.remain in 0..100)"剩余 ${data.remain}%" else "余量未知",
                            if(tall)22 else 16,Muted)
                    }
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Txt(block ?: when(r.tray){254->"外置料架";255,null->"点选料槽进料";else->"点选料槽进料 · 点当前槽退料"},
                    if(tall)26 else 20,if(r.current!=null)Mint else Muted,true,Modifier.weight(1f))
                if(units.size>1) units.forEach{u->
                    Action("${'A'+u}",Icons.Rounded.Album,filled=current==u){current=u}
                }
            }
        }
    }
}
