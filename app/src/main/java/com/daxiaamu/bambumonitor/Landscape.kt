package com.daxiaamu.bambumonitor

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val card=RoundedCornerShape(13.dp)
private val clockFormat=DateTimeFormatter.ofPattern("HH:mm")


@Composable fun SideRail(tab:Int,unread:Boolean,go:(Int)->Unit){
    BoxWithConstraints(Modifier.fillMaxHeight().background(Color(0xFF202835))){
        val big=maxHeight>=490.dp
        val pages=listOf(Triple(0,"首页",Icons.Rounded.Home),Triple(4,"耗材",Icons.Rounded.Album),
            Triple(5,"设备",Icons.Rounded.Tune),Triple(2,"智能",Icons.Rounded.Devices),Triple(3,"设置",Icons.Rounded.Settings))
        Column(Modifier.width(if(big)80.dp else if(maxHeight<380.dp)56.dp else 64.dp).selectableGroup()
            .verticalScroll(rememberScrollState()).height(maxHeight.coerceAtLeast(320.dp))){
            pages.forEach{(index,label,icon)->
                val selected=tab==index
                val tint=if(selected) Mint else White
                Box(Modifier.fillMaxWidth().weight(1f).selectable(selected,role=Role.Tab){go(index)},
                    contentAlignment=Alignment.Center){
                    if(selected) Box(Modifier.align(Alignment.CenterStart).fillMaxHeight(.45f).width(3.dp).background(Mint,CircleShape))
                    Box {
                        Glyph(icon,tint,if(big)36 else 27,label)
                        if(index==3 && unread)UpdateDot("设置有未读更新",Modifier.align(Alignment.TopEnd).offset(3.dp,(-2).dp))
                    }
                }
            }
        }
    }
}

@Composable private fun PresenceIcon(status:String){
    when(status){
        "", "未启用" -> Unit
        "有人" -> Glyph(Icons.Rounded.Person,Mint,27,status)
        "无人" -> Glyph(Icons.Rounded.PersonOff,Muted,27,status)
        "正在启动前摄", "检测中" -> Glyph(Icons.Rounded.PersonSearch,Blue,27,status)
        else -> Glyph(Icons.Rounded.WarningAmber,Amber,27,status)
    }
}

@Composable internal fun StatusLine(tab:Int,printerName:String,r:Report,lamp:Reading,online:Boolean,demo:Boolean,hasUpdate:Boolean,unread:Boolean,sensor:String,go:(Int)->Unit,send:(String,String)->Unit,fans:()->Unit,addDevice:()->Unit,leading:@Composable ()->Unit,exit:()->Unit){
    val time by produceState(LocalTime.now().format(clockFormat)){
        while(true){delay(60000-System.currentTimeMillis()%60000);value=LocalTime.now().format(clockFormat)}
    }
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val wide=maxWidth>=685.dp
        val fileLabel=maxWidth>=530.dp
        val title=when(tab){4->"${r.amsTitle} 耗材";5->"设备控制";FILE_BROWSER->"机内文件";2->"智能设备";3->"面板设置";else->printerName}
        Row(Modifier.fillMaxWidth().height(if(wide) 49.dp else 44.dp)
            .padding(start=if(tab==FILE_BROWSER)0.dp else 14.dp,end=14.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                leading()
                Txt(title,if(tab==0)17 else 19,White,true)
            }
            if(tab==2 && !demo){
                Row(Modifier.clip(CircleShape).background(Mint.copy(.13f)).clickable(onClick=addDevice)
                    .padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    Glyph(Icons.Rounded.Add,Mint,23)
                    Txt("添加",17,Mint,true)
                }
            }
            if(wide || tab==0){
                Box(Modifier.size(7.dp).background(if(online)Mint else Muted,CircleShape))
                Txt(if(online)r.status else "未连接",if(tab==0)13 else 15,if(online)Mint else Muted,tab!=0)
            }
            Spacer(Modifier.weight(1f))
            if(tab==0 && hasUpdate){
                Row(Modifier.clip(CircleShape).background(Blue.copy(.13f)).clickable(role=Role.Button){go(3)}
                    .padding(horizontal=10.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Txt("有更新",15,Blue,true)
                    if(unread)UpdateDot("首页有未读更新")
                }
            }
            if(demo) Txt("退出演示",15,Amber,true,Modifier.clickable(onClick=exit).padding(9.dp))
            if(tab==5){
                Row(Modifier.clip(CircleShape).background(Blue.copy(.13f)).clickable(onClick=fans)
                    .padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    Glyph(Icons.Rounded.Air,Blue,23)
                    Txt("风扇",17,Blue,true)
                }
                ChamberSwitch(lamp,online,send)
            }
            if(tab==0){
                if(fileLabel){
                    Row(Modifier.fillMaxHeight().clickable(role=Role.Button){go(FILE_BROWSER)}
                        .padding(vertical=6.dp).background(Mint.copy(.11f),RoundedCornerShape(10.dp))
                        .padding(horizontal=13.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        Glyph(Icons.Rounded.Folder,Mint,18)
                        Txt("文件",14,Mint)
                    }
                }else IconButton(onClick={go(FILE_BROWSER)}){Glyph(Icons.Rounded.Folder,Mint,27,"文件")}
            }
            if(!demo && tab!=3)PresenceIcon(sensor)
            Txt(time,if(tab==0)17 else 19,White,tab!=0)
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


@Composable internal fun Dashboard(app:PanelApp,r:Report,lamp:Reading,online:Boolean,message:String,demo:Boolean,
                          mock:DemoDevices,page:MonitorPage,select:(MonitorPage)->Unit,send:(String,String)->Unit,go:(Int)->Unit,openSmart:()->Unit,reprinted:(PrintPlan)->Unit,preview:()->Unit){
    val cfg by app.config.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=10.dp).padding(bottom=10.dp)){
        val compact=maxHeight<335.dp
        val tall=maxHeight>=455.dp
        val gap=10.dp
        val stacked=maxWidth<530.dp
        val bodyHeight=if(stacked) 350.dp else maxHeight.coerceAtLeast(300.dp)
        val h=when{tall->106.dp;compact->68.dp;else->80.dp}
        @Composable fun Task(mod:Modifier){
            Column(mod,verticalArrangement=Arrangement.spacedBy(gap)){
                key(cfg.printer,r.reprintKey(),online){
                    JobPanel(r,online,message,cfg.printer.ready,Modifier.weight(1f),send,{go(3)},preview){close->
                        ReprintPanel(app,r,cfg.printer,demo,{close();go(FILE_BROWSER)}){plan->close();reprinted(plan)}
                    }
                }
                val chamber=r.chamberTemp?.takeIf{online}
                val dense=chamber!=null && !tall
                Row(Modifier.fillMaxWidth().height(h),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    @Composable fun RowScope.shortcut(label:String,text:String,glyph:ImageVector,tint:Color,
                                                      dest:Int?=null){
                        Column(Modifier.weight(1f).fillMaxHeight().clip(card).background(SurfaceColor)
                            .then(if(dest!=null)Modifier.clickable{go(dest)} else Modifier)
                            .padding(horizontal=if(dense)1.dp else 5.dp),
                            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp,Alignment.CenterVertically)){
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
                                Glyph(glyph,tint,if(tall)21 else if(dense)13 else 16)
                                Txt(label,if(tall)17 else 12,Muted)
                            }
                            key(text){
                                Txt(text,if(tall)27 else if(compact)17 else 20,White,false,
                                    if(label=="AMS")Modifier.basicMarquee() else Modifier)
                            }
                        }
                    }
                    shortcut("喷嘴",(r.nozzle?.roundToInt()?.toString()?:"–")+"°",Icons.Rounded.Thermostat,Amber,5)
                    shortcut("热床",(r.bed?.roundToInt()?.toString()?:"–")+"°",Icons.Rounded.Layers,Blue,5)
                    if(chamber!=null)shortcut("腔温","${chamber.roundToInt()}°",Icons.Rounded.ViewInAr,Amber)
                    shortcut("AMS",r.current?:"–",Icons.Rounded.Album,Mint,4)
                }
            }
        }
        @Composable fun Monitor(mod:Modifier){
            Column(mod,verticalArrangement=Arrangement.spacedBy(gap)){
                CameraPanel(app,r,lamp,online,demo,false,Modifier.weight(1f).fillMaxWidth(),page,select,send,go)
                DeviceStrip(app,demo,mock,h,openSmart)
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())){
            if(stacked){
                Task(Modifier.fillMaxWidth().height(bodyHeight))
                Spacer(Modifier.height(gap))
                Monitor(Modifier.fillMaxWidth().height(bodyHeight))
            }else Row(Modifier.fillMaxWidth().height(bodyHeight),horizontalArrangement=Arrangement.spacedBy(gap)){
                val width=this@BoxWithConstraints.maxWidth-gap
                val monitorWidth=((bodyHeight-h-gap)*16f/9f).coerceIn(width*.51f,minOf(width*.59f,width-268.dp).coerceAtLeast(width*.51f))
                Task(Modifier.weight(1f).fillMaxHeight())
                Monitor(Modifier.width(monitorWidth).fillMaxHeight())
            }
        }
    }
}

@Composable private fun FinishStats(timing:PrintTiming,tall:Boolean,tight:Boolean,detail:()->Unit) {
    val today by produceState(java.time.LocalDate.now()){
        while(true){delay(60000-System.currentTimeMillis()%60000);value=java.time.LocalDate.now()}
    }
    Row(Modifier.fillMaxWidth().clickable(onClick=detail),verticalAlignment=Alignment.CenterVertically){
        @Composable fun RowScope.stat(icon:ImageVector,label:String,value:String?){
            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally,
                verticalArrangement=Arrangement.spacedBy(if(tall)8.dp else 4.dp)){
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    Glyph(icon,Blue,if(tall)21 else 15)
                    Txt(label,if(tall)17 else 12,Muted)
                }
                val size=when{
                    value==null -> if(tall)23 else 16
                    value.length>8 -> if(tall)21 else if(tight)15 else 18
                    value.length>5 -> if(tall)25 else if(tight)17 else 20
                    else -> if(tall)28 else if(tight)20 else 23
                }
                Box(Modifier.heightIn(min=if(tall)49.dp else if(tight)35.dp else 40.dp),
                    contentAlignment=Alignment.Center){
                    Txt(value?:"未记录",size,if(value==null)Muted else White)
                }
            }
        }
        stat(Icons.Rounded.Schedule,"完成时间",timing.end?.let{printTime(it,today=today)})
        VerticalDivider(Modifier.height(if(tall)60.dp else 42.dp),thickness=panelHairline(),color=Muted.copy(.4f))
        stat(Icons.Rounded.Timer,"打印耗时",timing.duration())
    }
}

@Composable private fun JobPanel(r:Report,online:Boolean,message:String,ready:Boolean,mod:Modifier,
                                  send:(String,String)->Unit,settings:()->Unit,preview:()->Unit,
                                  repeatPanel:@Composable (()->Unit)->Unit) {
    var detail by remember{mutableStateOf(false)}
    var history by remember{mutableStateOf(false)}
    val name=r.name.ifBlank{r.gcodeFile.substringAfterLast('/')}.ifBlank{when{r.printing->"当前任务";r.state=="FINISH"->"上次打印";else->"暂无打印任务"}}
    val completed=r.state=="FINISH"
    val layers="${r.layer?:"–"} / ${r.layers?:"–"}"
    val left=r.left
    val remaining=when{left==null->"–";left<60->"$left 分";else->"${left/60}h ${left%60}m"}
    val finish=if(r.printing && r.state!="PAUSE" && left!=null)
        "预计完成  "+LocalTime.now().plusMinutes(left.toLong()).format(clockFormat)
    else r.status
    BoxWithConstraints(mod.fillMaxWidth().clip(card).background(Brush.linearGradient(listOf(Color(0xFF303C4C),SurfaceColor)))){
        val tight=maxHeight<230.dp || maxWidth<335.dp
        val tall=maxHeight>=335.dp
        val pad=if(tight)11.dp else if(tall)24.dp else 15.dp
        val side=when{ !online->pad; tall->26.dp; maxWidth<280.dp->14.dp; tight->17.dp; else->20.dp }
        val top=if(online)maxHeight*.025f else pad
        val bottom=when{ !online->pad; r.printing->maxHeight*.02f; else->maxHeight*.085f }
        val progressBottom=if(r.printing)0.dp else maxHeight*.05f
        val body=maxHeight-top-bottom
        Column(Modifier.fillMaxSize().padding(start=side,end=side,top=top,bottom=bottom)
            .verticalScroll(rememberScrollState()).heightIn(min=body),
            verticalArrangement=Arrangement.SpaceBetween){
            if(online){
                Row(Modifier.fillMaxWidth().clickable{history=false;detail=true}.heightIn(min=if(tall)58.dp else 48.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Txt(when{
                        r.failedUnload -> "AMS 退料失败"
                        r.hasPrintFault -> "打印错误  0x${r.error.toString(16)}"
                        else -> name
                    },if(tall)21 else if(tight)14 else 16,
                        if(r.hasPrintFault)Red else White,r.hasPrintFault,Modifier.weight(1f).basicMarquee())
                    Glyph(Icons.Rounded.ChevronRight,Muted,18)
                }
                // Keep the percentage and its bar together as the card grows.
                Column(Modifier.fillMaxWidth().padding(bottom=progressBottom),
                    verticalArrangement=Arrangement.spacedBy(if(tall)10.dp else 6.dp)){
                    Row(Modifier.fillMaxWidth()){
                        Txt((r.progress?.toString()?:"–")+"%",if(tall)46 else if(tight)28 else 33,Mint,true,Modifier.weight(1f).alignByBaseline())
                        if(completed)Txt(layers,if(tall)19 else if(tight)13 else 15,Muted,modifier=Modifier.alignByBaseline())
                        if(r.printing){
                            Txt("剩余",if(tall)17 else 12,Muted,modifier=Modifier.alignByBaseline().padding(end=7.dp))
                            Txt(remaining,if(tall)26 else if(tight)17 else 20,White,modifier=Modifier.alignByBaseline())
                        }
                    }
                    val fraction=(r.progress?:0).coerceIn(0,100)/100f
                    Box(Modifier.fillMaxWidth().height(if(tall)4.5.dp else 3.dp).progressSemantics(fraction)
                        .clip(CircleShape).background(Color(0xFF536176))){
                        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Mint,CircleShape))
                    }
                }
                if(completed)FinishStats(r.timing,tall,tight){history=true;detail=true}
                else Row(Modifier.fillMaxWidth().padding(vertical=if(r.printing)5.dp else 0.dp),
                    horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                    val size=if(tall)18 else if(tight)13 else 14
                    Txt(finish,size,White)
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        Glyph(Icons.Rounded.Layers,Muted,size+1)
                        Txt(layers,size,Muted)
                    }
                }
                if(r.printing)PrintControls(r,send)
            }else{
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Glyph(Icons.Rounded.Wifi,Mint,if(tall)34 else 24)
                    Txt("局域网打印机",if(tall)24 else 16,Muted,true)
                }
                Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Txt(if(ready)message else "连接拓竹打印机",if(tall)34 else if(tight)22 else 26,White,true,lines=2)
                    Txt(if(ready)"检查打印机和网络，将自动重试" else "可自动查找，备好 8 位访问码",if(tall)20 else 15,Muted,lines=2)
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Action(if(ready)"检查设置" else "连接打印机",Icons.Rounded.Wifi,Modifier.weight(1.2f),filled=true,click=settings,compact=true)
                    Action("查看演示",Icons.Rounded.PlayArrow,Modifier.weight(1f),White,click=preview,compact=true)
                }
            }
        }
    }
    if(!detail)return
    val hasJob=online && (r.name.isNotBlank() || r.gcodeFile.isNotBlank()) && !r.printing
    val repeatable=hasJob && r.manualBlock==null
    Sheet("打印任务",{detail=false},maxWidth=if(repeatable)700.dp else 520.dp,header={
        if(repeatable)Txt(if(history)"重打  ›" else "详情  ›",17,Blue,true,
            Modifier.clickable{history=!history}.padding(horizontal=12.dp,vertical=10.dp))
    }){
        if(repeatable && !history){
            Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(7.dp)){
                repeatPanel{detail=false}
            }
            return@Sheet
        }
        Txt(name,22,White,true,lines=5)
        if(hasJob && !repeatable)Txt("重打 · "+r.manualBlock,17,Amber,lines=2)
        Txt("当前层  ${r.layer?:"–"} / ${r.layers?:"–"}",20)
        Txt(if(r.printing)"剩余  $remaining    $finish" else finish,19,lines=2)
        if(completed || r.printing){
            r.timing.start?.let{ Txt("开始时间  "+printTime(it,true),19) }
            r.timing.end?.let{ Txt("完成时间  "+printTime(it,true),19) }
            if(completed){
                r.timing.duration()?.let{ Txt("打印耗时  $it（含暂停）",19,White,true) }
                if(r.timing.end==null)Txt("没有收到这次打印的完成时间。下次请保持面板连接，直到打印结束。",18,Muted,lines=3)
                else if(r.timing.start==null)Txt("缺少开始时间，无法计算本次耗时。",18,Muted,lines=2)
            }
        }
        if(r.cancelledTask)Txt("任务取消  0x0300400C",19,Muted)
        else if(r.hasPrintFault)Txt("错误码  0x${r.error.toString(16)}",19,Red)
    }
}

enum class MonitorPage(val description:String){
    MODEL("3D 模拟"),CAMERA("机内实况"),PRINTER("设备外观");
    fun turn(step:Int)=entries[(ordinal+step+entries.size)%entries.size]
    companion object {
        fun read(value:String?)=entries.firstOrNull{it.name==value}
    }
}

@Composable internal fun BoxScope.FullscreenBack(label:String,onBack:()->Unit){
    PanelBack(label,Modifier.align(Alignment.TopStart),overlay=true,onBack=onBack)
}

@Composable fun CameraPanel(app:PanelApp,r:Report,lamp:Reading,online:Boolean,demo:Boolean,full:Boolean,mod:Modifier,
                           page:MonitorPage,select:(MonitorPage)->Unit,send:(String,String)->Unit,go:(Int)->Unit){
    val cfg by app.config.collectAsState()
    val camera=page==MonitorPage.CAMERA && !demo && cfg.printer.ready
    val frame=if(camera)app.bambu.frame.collectAsState().value else null
    val bitmap=frame?.bitmap
    val model=LocalModel.current
    val scene=model?.preview
    val expand={go(FULL_PRINTER)}
    val pill=BG.copy(.82f)
    Box(mod.clip(if(full) RectangleShape else card).background(Color(0xFF10171C))
        .testTag(page.description)
        .then(if(full)Modifier else Modifier.clickable(onClick=expand)),contentAlignment=Alignment.Center){
        when(page){
            MonitorPage.CAMERA -> {
                if(bitmap!=null)Image(bitmap.asImageBitmap(),"打印机机内画面",Modifier.fillMaxSize(),
                    contentScale=if(full)ContentScale.Fit else ContentScale.Crop)
                else Txt(when{
                    demo -> "演示中未连接相机"
                    !camera -> "请先连接打印机"
                    else -> frame?.note?:"正在连接相机"
                },17,Muted,true,Modifier.padding(horizontal=50.dp),lines=2)
            }
            MonitorPage.PRINTER -> MachineView(app,if(demo)Printer() else cfg.printer,r,lamp.displayed,Modifier.fillMaxSize())
            MonitorPage.MODEL -> {
                if(scene!=null && scene.available)ModelView(scene,full,Modifier.fillMaxSize(),r)
                else Column(Modifier.padding(horizontal=50.dp),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.spacedBy(5.dp)){
                    val text=when{
                        !online -> "请先连接打印机"
                        !r.printing -> "等待打印任务"
                        else -> scene?.status?.ifBlank{null}?:"等待任务信息"
                    }
                    val busy=text.endsWith("…")
                    if(busy)CircularProgressIndicator(Modifier.size(30.dp),color=Mint)
                    else Glyph(Icons.Rounded.ViewInAr,Muted,34)
                    Txt(text,17,Muted,true)
                    if(!busy && model!=null)TextButton(onClick=model.retry){Txt("重新读取",17,Mint,true)}
                }
            }
        }
        @Composable fun arrow(step:Int,alignment:Alignment){
            IconButton(onClick={select(page.turn(step))},modifier=Modifier.align(alignment).padding(horizontal=3.dp).size(48.dp)){
                Box(Modifier.size(if(full)36.dp else 31.dp).background(pill,CircleShape),contentAlignment=Alignment.Center){
                    Glyph(if(step==1)Icons.Rounded.ChevronRight else Icons.Rounded.ChevronLeft,White,if(full)30 else 25,
                        if(step==1)"下一画面" else "上一画面")
                }
            }
        }
        arrow(-1,Alignment.CenterStart)
        arrow(1,Alignment.CenterEnd)
        if(full)FullscreenBack("返回工作台"){go(0)}
        else IconButton(onClick=expand,modifier=Modifier.align(Alignment.TopEnd).padding(3.dp).size(48.dp)){
            Box(Modifier.size(32.dp).background(pill,CircleShape),contentAlignment=Alignment.Center){
                Glyph(Icons.Rounded.Fullscreen,White,22,"放大画面")
            }
        }
        if(online) ChamberSwitch(lamp,true,send,Modifier.align(Alignment.BottomEnd).padding(if(full)7.dp else 3.dp),
            overlay=true,compact=!full)
        if(full && !online && !cfg.printer.ready)
            Action("连接打印机",Icons.Rounded.Wifi,Modifier.align(Alignment.BottomCenter).padding(12.dp),filled=true){go(3)}
    }
}
private fun Spool?.tint()=runCatching{Color(android.graphics.Color.parseColor("#"+this?.color))}.getOrDefault(Color(0xFF536174))

internal class DemoDevices {
    var devices by mutableStateOf(listOf(Device(name="工作灯",rule=Rule.PERSON),
        Device(name="排风扇",rule=Rule.AMS),Device(name="打印间",route=Route.MI,model="xiaomi.sensor_ht.mini")))
    private val switches=mutableStateMapOf("工作灯" to true,"排风扇" to false)
    fun reading(d:Device)=if(d.isMeter)Reading(note="",climate=Climate(23.5,42.0)) else Reading(switches[d.name],note="")
    fun toggle(d:Device,on:Boolean){switches[d.name]=on}
}

@Composable internal fun DemoDeviceGrid(mock:DemoDevices){
    DeviceGrid(mock.devices,{mock.devices=it}){d->
        DeviceShortcut(d,mock.reading(d),110.dp,Modifier.fillMaxWidth().height(110.dp),{}){mock.toggle(d,it)}
    }
}

@Composable private fun DeviceStrip(app:PanelApp,demo:Boolean,mock:DemoDevices,height:Dp,open:()->Unit){
    val cfg by app.config.collectAsState()
    val readings by app.readings.collectAsState()
    val list=if(demo)mock.devices else cfg.devices
    if(list.isEmpty()){
        Action("添加智能设备",Icons.Rounded.Add,Modifier.fillMaxWidth().height(height),click=open,compact=height<95.dp)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)){
        val gap=if(maxWidth<330.dp)6.dp else 8.dp
        // Reserve just enough of the next card to make horizontal scrolling visible.
        val peek=(maxWidth*.065f).coerceIn(18.dp,40.dp)
        fun cardWidth(count:Int):Dp {
            val overflow=if(list.size>count)gap+peek else 0.dp
            return (maxWidth-gap*(count-1)-overflow)/count
        }
        val minimum=with(LocalDensity.current){80.sp.toDp().coerceAtLeast(80.dp)}
        val width=cardWidth(minOf(list.size,if(cardWidth(3)>=minimum)3 else 2))
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(gap)){
            list.forEach{d->
                key(d.key){
                    val state=if(demo)mock.reading(d) else readings[d.key]?:Reading()
                    DeviceShortcut(d,state,height,Modifier.width(width).fillMaxHeight(),open,narrow=width<100.dp){
                        if(demo)mock.toggle(d,it) else app.sync(d,it)
                    }
                }
            }
        }
    }
}

@Composable private fun DeviceShortcut(d:Device,state:Reading,height:Dp,mod:Modifier,open:()->Unit,
                                       narrow:Boolean=false,toggle:(Boolean)->Unit){
    if(d.isMeter){
        val climate=state.climate
        Column(mod.clip(card).background(SurfaceColor)
            .clickable(onClick=open).padding(horizontal=if(narrow)5.dp else 10.dp),verticalArrangement=Arrangement.Center){
            Txt(d.name,if(height>95.dp)16 else 12,Muted,false,Modifier.basicMarquee())
            val size=if(height>95.dp)19 else 15
            when{
                state.unconfirmed -> Txt("上次 "+(climate?.compact ?: "无数据"),size,Amber,true,Modifier.basicMarquee())
                climate!=null -> BasicText(climate.compact,maxLines=if(narrow && climate.compact.length>12)2 else 1,
                    style=TextStyle(color=White,fontWeight=FontWeight.Normal,lineHeight=1.35.em),
                    autoSize=TextAutoSize.StepBased(minFontSize=12.sp,maxFontSize=size.sp))
                else -> Txt(if(state.busy)"读取中…" else "等待同步",size,White,true,Modifier.basicMarquee())
            }
        }
        return
    }
    val on=state.displayed
    val tint=if(on!=true || state.unconfirmed)Muted else if(d.rule==Rule.PERSON)Amber else Mint
    Column(mod.clip(card)
        .background(if(on==true)tint.copy(.15f) else SurfaceColor)
        .clickable(enabled=!state.busy){
            when {
                on==null || state.unconfirmed -> open()
                else -> toggle(!on)
            }
        }.padding(horizontal=if(narrow)8.dp else 12.dp),verticalArrangement=Arrangement.Center){
        Row(verticalAlignment=Alignment.CenterVertically){
            Glyph(icon(d),tint,if(height>95.dp)25 else 18)
            Spacer(Modifier.weight(1f))
            Txt(when{on==null && state.busy->"同步中";on==null || state.unconfirmed->"检查";on->"已开";else->"已关"},
                if(height>95.dp)17 else 12,tint)
        }
        Txt(d.name,if(height>95.dp)19 else 15,White,false,Modifier.basicMarquee(iterations=Int.MAX_VALUE))
    }
}

@Composable internal fun SpoolPage(r:Report,block:String?,online:Boolean,edit:(Spool)->Unit,choose:(Int)->Unit){
    val units=r.amsUnits
    var current by remember(r.tray,units){mutableIntStateOf(r.activeAms.takeIf{it in units}?:units.first())}
    val numbers=r.unitSlots(current)
    val extended=numbers.any{it !in 0..15} || r.rack!=null
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=12.dp).padding(bottom=12.dp)){
        val tall=maxHeight>450.dp
        val gap=if(numbers.size>7)4.dp else if(numbers.size>4)6.dp else 10.dp
        val selectorWidth=maxWidth*.42f
        val width=((maxWidth-gap*(numbers.size-1))/numbers.size.coerceAtLeast(1)).coerceAtLeast(72.dp)
        val compact=width<136.dp
        val scroll=rememberScrollState()
        val density=androidx.compose.ui.platform.LocalDensity.current
        val activeIndex=numbers.indexOf(r.tray)
        LaunchedEffect(current,activeIndex,width,scroll.maxValue){
            if(scroll.maxValue!=Int.MAX_VALUE)scroll.scrollTo(with(density){
                ((width+gap)*activeIndex-(maxWidth-width)/2).roundToPx().coerceAtLeast(0)
            })
        }
        val h=maxHeight.coerceAtLeast(282.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).height(h),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            val rack=Rack.forUnit(current)
            if(rack!=null && numbers.size==rack.count){
                RackCards(rack,r,online,edit,choose,Modifier.weight(1f).fillMaxWidth())
            }else Row(Modifier.weight(1f).fillMaxWidth().horizontalScroll(scroll),horizontalArrangement=Arrangement.spacedBy(gap)){
                numbers.forEach{n->
                    val data=r.slots.find{it.number==n}
                    val active=n==r.tray
                    val tint=data.tint()
                    val missing=!r.present(n)
                    Column(Modifier.width(width).fillMaxHeight().clip(card)
                        .background(if(active)Color(0xFF2F4033) else SurfaceColor)
                        .border(2.dp,if(active)Mint else Color.Transparent,card)
                        .clickable(enabled=n.hasTrayAddress() && (!missing || active)){choose(if(active)255 else n)}
                        .padding(if(compact)5.dp else 10.dp),
                        verticalArrangement=Arrangement.spacedBy(5.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Txt(slotName(n),if(compact)18 else if(tall)26 else 19,if(active)Mint else White,true)
                            Spacer(Modifier.weight(1f))
                            if(active && compact)Glyph(Icons.Rounded.CheckCircle,Mint,20,"使用中")
                            else if(active)Txt("使用中",if(tall)22 else 16,Mint,true)
                        }
                        val spool=data?.takeIf{r.hasReel(n)}
                        SpoolGauge(spool,tint,tall && !compact,Modifier.weight(1f).fillMaxWidth(),compact)
                        val material=spool?.type?.ifBlank{"未设置材质"} ?: if(extended && data!=null)"空槽" else "未识别"
                        Txt(material,if(compact)17 else if(tall)27 else 20,if(spool==null)Muted else White,true,Modifier.basicMarquee(iterations=Int.MAX_VALUE))
                        StockButton(spool,tall && !compact,online,compact){if(spool!=null)edit(spool)}
                    }
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Txt(r.usageNote.ifBlank{if(extended)when{
                    !online -> "等待打印机连接"
                    numbers.none{n->r.slots.any{it.number==n}} -> "正在获取耗材数据"
                    r.tray in numbers -> "${slotName(requireNotNull(r.tray))} 使用中 · ${r.current.orEmpty()}"
                    else -> "已装载 ${numbers.count{r.hasReel(it)}} / ${numbers.size}"
                } else block ?: when(r.tray){254->"外置料架";255,null->"点选料槽进料";else->"点选料槽进料 · 点当前槽退料"}},
                    if(tall)26 else 20,if(r.current!=null)Mint else Muted,true,
                    Modifier.weight(1f).basicMarquee(iterations=Int.MAX_VALUE))
                if(online)r.amsTemps[current]?.let{temp->
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        Glyph(Icons.Rounded.Thermostat,Amber,if(tall)28 else 22)
                        Txt("温度 ${temp.roundToInt()}°",if(tall)26 else 20,White,true)
                    }
                }
                if(online)r.amsHumidity[current]?.label?.let{label->
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        Glyph(Icons.Rounded.WaterDrop,Blue,if(tall)28 else 22)
                        Txt(label,if(tall)26 else 20,White,true)
                    }
                }
                if(units.size>1)Row(Modifier.widthIn(max=selectorWidth).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    units.forEach{u->Action(unitName(u),Icons.Rounded.Album,filled=current==u){current=u}}
                }
            }
        }
    }
}

@Composable private fun RackCards(rack:Rack,r:Report,online:Boolean,edit:(Spool)->Unit,
                                  choose:(Int)->Unit,modifier:Modifier){
    BoxWithConstraints(modifier){
        val gap=if(maxWidth>=710.dp)9.dp else 6.dp
        val columns=rack.rows.last().size
        val width=(maxWidth-gap*(columns-1))/columns
        val tall=maxHeight>=345.dp && width>=155.dp
        val compact=width<128.dp
        Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(gap)){
            rack.rows.forEach{row->
                Row(Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(gap,Alignment.CenterHorizontally)){
                    row.forEach{index->
                        val n=rack.base+index
                        val active=r.tray==n
                        val data=r.slots.find{it.number==n}
                        val spool=data?.takeIf{r.hasReel(n)}
                        Column(Modifier.width(width).fillMaxHeight().clip(card)
                            .background(if(active)Color(0xFF2F4033) else SurfaceColor)
                            .border(2.dp,if(active)Mint else Color.Transparent,card)
                            .padding(if(tall)9.dp else 5.dp),
                            verticalArrangement=Arrangement.spacedBy(if(tall)6.dp else 3.dp)){
                            Row(Modifier.fillMaxWidth().weight(1f)
                                .clickable(enabled=r.present(n) || active){choose(if(active)255 else n)},
                                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                                SpoolGauge(spool,spool.tint(),false,Modifier.weight(1.14f).fillMaxHeight(),!tall)
                                Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
                                        Txt(slotName(n),if(tall)24 else 18,if(active)Mint else if(spool!=null)White else Muted,true)
                                        if(active)Glyph(Icons.Rounded.CheckCircle,Mint,if(tall)20 else 15,"使用中")
                                    }
                                    val material=if(data==null)"—" else if(spool==null)"空槽" else spool.type.ifBlank{"未设置"}
                                    Txt(material,if(tall)20 else if(compact)15 else 17,if(spool==null)Muted else White,true,
                                        Modifier.basicMarquee(iterations=Int.MAX_VALUE))
                                }
                            }
                            if(spool!=null)StockButton(spool,tall,online,compact,short=!tall){edit(spool)}
                            else Spacer(Modifier.height(if(tall)54.dp else 38.dp))
                        }
                    }
                }
            }
        }
    }
}
