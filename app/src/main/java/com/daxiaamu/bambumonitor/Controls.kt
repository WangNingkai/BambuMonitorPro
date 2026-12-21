package com.daxiaamu.bambumonitor

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable internal fun ChamberSwitch(lamp:Reading,online:Boolean,send:(String,String)->Unit,mod:Modifier=Modifier,
                                      overlay:Boolean=false,compact:Boolean=false){
    val can=online && lamp.canToggle
    val on=lamp.displayed==true
    // Size the painted pill separately from the touch target on the camera.
    val pill=if(overlay)Modifier.graphicsLayer{
        if(compact){scaleX=.84f;scaleY=.84f}
    }.background(BG.copy(.88f),CircleShape).padding(horizontal=9.dp) else Modifier
    Row(mod.height(if(overlay)48.dp else 46.dp).toggleable(value=on,enabled=can,role=Role.Switch){
        send("ledctrl",if(it)"on" else "off")
    }.semantics{contentDescription="腔灯"}.then(pill),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Glyph(Icons.Rounded.Lightbulb,if(on)Amber else Muted,25)
        // The row owns input. Keep the thumb and track colors steady while awaiting feedback.
        Switch(checked=on,onCheckedChange=null,enabled=online && lamp.on!=null,
            colors=SwitchDefaults.colors(checkedTrackColor=Amber,checkedThumbColor=BG,
                disabledCheckedTrackColor=Amber.copy(.65f),disabledCheckedThumbColor=BG))
    }
}

@Composable internal fun Controls(app:PanelApp,tab:Int,r:Report,link:Link,demo:Boolean,visible:Boolean,run:(Manual)->Unit,simulate:(Spool)->Unit){
    val until by app.bambu.manualUntil.collectAsState()
    val clockTick by produceState(now(),visible){while(visible){value=now();delay(400)}}
    val tick=maxOf(clockTick,now())
    val connectionBlock=when{
        !visible -> "面板未激活"
        demo -> null
        !link.online -> "等待打印机连接"
        until>tick -> "操作间隔  ${(until-tick+999)/1000} 秒"
        else -> link.staleBlock(tick)
    }
    val block=connectionBlock ?: r.manualBlock
    val axisBlock=connectionBlock ?: r.recoveryBlock
    val changeBlock=connectionBlock ?: r.changeBlock
    var pending by remember{mutableStateOf<Manual?>(null)}
    var picking by remember{mutableStateOf(false)}
    var heater by remember{mutableStateOf<Boolean?>(null)}
    var unlocked by remember{mutableLongStateOf(0L)}
    LaunchedEffect(tab,visible,link.online,demo){
        if(tab==5 && visible && link.online && !demo)app.bambu.refreshAxes()
    }
    LaunchedEffect(visible,link.online,r.connectionId,r.kind,r.rack,r.state,r.homeBits,r.noAxisFeedback,r.busyAms,r.error){
        pending=null;picking=false;heater=null;unlocked=0
    }
    // A local ::ask reference compares equal across recompositions even when it
    // captured different home bits. Retained click handlers must use the latest report.
    val latestAsk=rememberUpdatedState<(Manual)->Unit>{ request ->
        // For an explicit zero flag, require the operator to confirm every single jog.
        val action=if(request is Manual.Move && r.noAxisFeedback)
            Manual.Move(request.axis,request.step,confirmedHome=true) else request
        if(action is Manual.Move && !demo && action.blocked(r)!=null)app.bambu.refreshAxes()
        val reason=connectionBlock ?: action.blocked(r)
        when{
            reason!=null->app.notice(reason)
            action is Manual.Move && !r.failedUnload && !action.confirmedHome && now()<unlocked ->run(action)
            else -> pending=action
        }
    }
    val ask:(Manual)->Unit=remember { { request -> latestAsk.value(request) } }
    var editing by remember(visible,link.online){mutableStateOf<Spool?>(null)}
    editing?.let{s->StockEditor(app,r,s,demo,connectionBlock ?: r.idleBlock,simulate){editing=null}}
    if(tab==4)SpoolPage(r,changeBlock,demo || link.online,{editing=it}){ask(r.change(it))}
    else PrinterPage(r,axisBlock,block==null,changeBlock==null,unlocked>tick,ask,{picking=true},{heater=it})
    if(picking)Sheet("选择 AMS 料槽",{picking=false}){
        val list=r.slots.filter{r.present(it.number)}
        if(list.isEmpty()) Hint("没有识别到可用的 AMS 料槽")
        list.forEach { s->
            val active=s.number==r.tray
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Line)
                .clickable(enabled=!active){picking=false;ask(r.change(s.number))}.padding(14.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
                val tint=runCatching{Color(android.graphics.Color.parseColor("#"+s.color))}.getOrDefault(Muted)
                Glyph(Icons.Rounded.Album,tint,30)
                Txt("${slotName(s.number)}    ${s.type}",20,White,true,Modifier.weight(1f))
                Txt(if(active)"使用中" else "进料  ›",18,if(active)Muted else Mint,true)
            }
        }
    }
    heater?.let { bed->TemperatureSheet(bed,r,{heater=null}){heater=null;ask(Manual.Heat(bed,it))} }
    pending?.let { action->
        val reason=connectionBlock ?: action.blocked(r)
        Sheet((if(demo)"演示 · " else "")+action.labelFor(r.kind),{pending=null}){
            val msg=when(action){
                Manual.Home -> "喷头和热床将移动。取下成品，清空运动范围，确认热床下方无异物。完成前请勿伸手或继续操作。"
                is Manual.Move -> if(action.confirmedHome)"打印机未提供分轴状态。请目视确认已完成回零、机器已停稳，成品已取下且运动范围无遮挡。仅执行这一步。" else "确认已取下成品，喷头和热床周围无遮挡。执行本次移动后，30 秒内点按方向键会直接移动。"
                is Manual.Fan -> "调整风扇转速"
                is Manual.Feed -> "当前喷嘴 ${r.nozzle?.roundToInt()}°C。确认温度适合所装耗材，喷嘴下方有足够空间，手已离开喷嘴。"
                is Manual.Change -> "当前 ${slotName(action.from?:255)}   →   ${if(action.to==255)"退回 AMS" else slotName(action.to)}  ${action.type}\n打印机会自动加热、移动和送退料。请清空运动范围，确认料路通畅，留意机身提示。"
                is Manual.Heat -> if(action.target==0)"将目标温度设为 0°C，降温需要时间。" else if(r.printing)"打印中调整热床可能影响附着力，后续切片指令可能覆盖设定。" else "请确认温度适合耗材及打印板。加热期间请在场看护，用完请停止加热。"
            }
            val prompt=when{
                action is Manual.Change && r.rack!=null ->
                    "打印机会加热并移动。请清空运动范围，按机身提示手动送入或抽出耗材。"
                r.stopped && action is Manual.Change && action.to==255 ->
                    "确认打印机已停稳、料路通畅，退回 ${slotName(action.from?:255)}。打印机会加热并移动，请清空运动范围，远离喷头和热床。"
                r.failedUnload && action is Manual.Move -> "AMS 退料失败。确认已停稳、已回零，打印件已取下，料路无牵拉，运动范围无遮挡。仅移动这一步。"
                r.failedUnload && action===Manual.Home -> "AMS 退料失败。确认已停稳、料路无牵拉后再回零。"+msg
                r.failedUnload -> "AMS 退料失败。请确认机器已停稳，手已远离喷嘴。"+msg
                r.stopped -> "请确认打印机已停稳。"+msg
                else -> msg
            }
            Txt(reason ?: prompt,18,if(reason==null)Muted else Amber,lines=6)
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Action("取消",Icons.Rounded.Close,Modifier.weight(1f),White){pending=null}
                Action(action.confirmLabel,Icons.Rounded.Check,Modifier.weight(1f),enabled=reason==null,filled=true){
                    if(pending===action){
                        pending=null
                        unlocked=if(action is Manual.Move && !r.failedUnload && !action.confirmedHome)now()+30000 else 0
                        run(action)
                    }
                }
            }
        }
    }
}

@Composable private fun TemperatureSheet(bed:Boolean,r:Report,close:()->Unit,apply:(Int)->Unit){
    val range=if(bed)30..(r.kind?.bedLimit ?: 100) else 170..280
    val presets=if(bed)listOf(40,55,60,65,minOf(90,range.last)) else listOf(200,220,240,260)
    val current=if(bed)r.bedTarget else r.nozzleTarget
    var value by remember(bed,r.kind){mutableIntStateOf(current?.takeIf{it in range}?:presets[1])}
    Sheet(if(bed)"热床目标温度" else "喷嘴目标温度",close){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            for(step in listOf(5,1))Key("−$step",Modifier.weight(1f).height(50.dp)){value=(value-step).coerceIn(range)}
            Box(Modifier.weight(1.65f),contentAlignment=Alignment.Center){Txt("$value°C",25,Amber,true)}
            for(step in listOf(1,5))Key("+$step",Modifier.weight(1f).height(50.dp)){value=(value+step).coerceIn(range)}
        }
        Steps(presets,value,Modifier.fillMaxWidth().height(46.dp),{ "$it°" }){value=it}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Action("停止加热",Icons.Rounded.PowerSettingsNew,Modifier.weight(1f),Blue){apply(0)}
            Action("设置温度",Icons.Rounded.Thermostat,Modifier.weight(1f),filled=true){apply(value)}
        }
    }
}

@Composable private fun Steps(options:List<Int>,selected:Int,mod:Modifier,label:(Int)->String,pick:(Int)->Unit){
    Row(mod.clip(RoundedCornerShape(11.dp)).background(BG).padding(3.dp),
        horizontalArrangement=Arrangement.spacedBy(3.dp)){
        options.forEach { v->
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(9.dp))
                .background(if(selected==v)Mint else Color.Transparent).clickable{pick(v)},contentAlignment=Alignment.Center){
                Txt(label(v),17,if(selected==v)BG else Muted,true)
            }
        }
    }
}

@Composable private fun Key(label:String,mod:Modifier,icon:ImageVector?=null,tint:Color=White,enabled:Boolean=true,click:()->Unit){
    val color=if(enabled)tint else Muted.copy(alpha=.65f)
    Row(mod.clip(RoundedCornerShape(12.dp)).background(if(enabled && tint!=White)tint.copy(.14f) else Line)
        .clickable(enabled=enabled,onClick=click),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(4.dp,Alignment.CenterHorizontally)){
        if(icon!=null)Glyph(icon,color,22)
        Txt(label,19,color,true)
    }
}
@Composable private fun PrinterPage(r:Report,block:String?,canFeed:Boolean,canChange:Boolean,unlocked:Boolean,
    ask:(Manual)->Unit,pick:()->Unit,heat:(Boolean)->Unit){
    var step by remember{mutableIntStateOf(10)}
    var length by remember{mutableIntStateOf(5)}
    val can=block==null
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=10.dp).padding(bottom=9.dp)){
        val h=maxHeight.coerceAtLeast(292.dp)
        val wide=maxWidth>=644.dp
        val stacked=maxWidth<530.dp
        val big=h>420.dp
        @Composable fun Axes(mod:Modifier){
            Column(mod.clip(RoundedCornerShape(18.dp)).background(SurfaceColor).padding(10.dp),
                verticalArrangement=Arrangement.spacedBy(7.dp)){
                Row(Modifier.height(if(big)56.dp else 42.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Txt("步距",if(big)23 else 18,White,true)
                    Steps(listOf(1,10,100),step,Modifier.weight(1f).fillMaxHeight(),{if(it==1)"0.1" else (it/10).toString()}){step=it}
                    Txt("mm",16,Muted,true)
                }
                Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    Column(Modifier.weight(3f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        @Composable fun RowScope.move(axis:Char,sign:Int){
                            Key("$axis"+if(sign>0)"+" else "−",Modifier.weight(1f).fillMaxHeight(),enabled=can){ask(Manual.Move(axis,sign*step))}
                        }
                        @Composable fun ColumnScope.yRow(sign:Int){
                            Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                Spacer(Modifier.weight(1f));move('Y',sign);Spacer(Modifier.weight(1f))
                            }
                        }
                        yRow(1)
                        Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            move('X',-1)
                            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(Mint.copy(.15f))
                                .clickable(enabled=can){ask(Manual.Home)},contentAlignment=Alignment.Center){
                                Column(horizontalAlignment=Alignment.CenterHorizontally){
                                    Glyph(Icons.Rounded.Home,if(can)Mint else Muted,if(big)32 else 22)
                                    Txt("回零",16,if(can)Mint else Muted,true)
                                }
                            }
                            move('X',1)
                        }
                        yRow(-1)
                    }
                    Column(Modifier.weight(1.07f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(7.dp)){
                        listOf(true,false).forEach { up->
                            val z=(r.kind ?: PrinterKind.P1S).zStep(up,step)
                            val label=if(r.kind?.aSeries==true) (if(up)"头升" else "头降") else (if(up)"床升" else "床降")
                            Column(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Blue.copy(.13f))
                                .clickable(enabled=can){ask(Manual.Move('Z',z))},horizontalAlignment=Alignment.CenterHorizontally,
                                verticalArrangement=Arrangement.Center){
                                Glyph(if(up)Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,if(can)Blue else Muted,24)
                                Txt(label,18,if(can)White else Muted,true)
                                Txt(if(z<0)"Z−" else "Z+",15,if(can)Blue else Muted,true)
                            }
                        }
                    }
                }
                Txt(block ?: when{
                    r.failedUnload -> "AMS 退料失败 · 逐次确认"
                    unlocked -> "已解锁 · 点按直接移动"
                    else -> r.axisStatus
                },
                    if(big)21 else 16,when{block!=null || r.failedUnload->Amber;unlocked->Mint;else->Muted},true,Modifier.align(Alignment.CenterHorizontally))
            }
        }
        @Composable fun Tools(mod:Modifier){
            Column(mod,verticalArrangement=Arrangement.spacedBy(8.dp)){
                Row(Modifier.weight(.9f),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    for(bed in listOf(false,true)){
                        val v=if(bed)r.bed else r.nozzle
                        val target=if(bed)r.bedTarget else r.nozzleTarget
                        Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(SurfaceColor)
                            .clickable{heat(bed)}.padding(horizontal=if(wide)12.dp else 7.dp),verticalArrangement=Arrangement.Center){
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                                Glyph(if(bed)Icons.Rounded.Layers else Icons.Rounded.Thermostat,if(bed)Blue else Amber,21)
                                Txt(if(bed)"热床" else "喷嘴",if(big)22 else 17,Muted,true,Modifier.weight(1f))
                                Glyph(Icons.Rounded.Edit,Muted,18)
                            }
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Txt("${v?.roundToInt()?:"–"}°",if(big)38 else if(wide)27 else 23,White,true)
                                Txt(" / ${target?:"–"}°",if(big)24 else if(wide)18 else 16,Muted,true)
                            }
                        }
                    }
                }
                Column(Modifier.weight(1.26f).clip(RoundedCornerShape(16.dp)).background(SurfaceColor).padding(horizontal=9.dp,vertical=7.dp),
                    verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Row(Modifier.weight(.86f),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        Txt("热端",if(big)22 else 18,White,true)
                        Steps(listOf(1,5,10),length,Modifier.weight(1f).fillMaxHeight(),{it.toString()}){length=it}
                        Txt("mm",16,Muted,true)
                    }
                    Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        Key("挤出",Modifier.weight(1f).fillMaxHeight(),Icons.Rounded.South,Amber,canFeed){ask(Manual.Feed(length,r.tray))}
                        Key("回抽",Modifier.weight(1f).fillMaxHeight(),Icons.Rounded.North,White,canFeed){ask(Manual.Feed(-length,r.tray))}
                    }
                }
                Column(Modifier.weight(1.1f).clip(RoundedCornerShape(16.dp)).background(SurfaceColor).padding(horizontal=9.dp,vertical=7.dp),
                    verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Row(Modifier.weight(.66f),verticalAlignment=Alignment.CenterVertically){
                        Txt("AMS",if(big)22 else 18,White,true,Modifier.weight(1f))
                        Txt(if(r.busyAms)"换料 / 忙碌" else if(r.tray==null)"等待料槽" else "${slotName(r.tray)}  ${r.current.orEmpty()}",
                            if(big)21 else 17,Muted,true)
                    }
                    Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        Key("进料",Modifier.weight(1f).fillMaxHeight(),Icons.Rounded.Login,Mint,canChange,pick)
                        Key("退料",Modifier.weight(1f).fillMaxHeight(),Icons.Rounded.Logout,White,canChange && r.tray?.hasTrayAddress()==true){ask(r.change(255))}
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
            if(stacked){
                Axes(Modifier.fillMaxWidth().height(h))
                Spacer(Modifier.height(9.dp))
                Tools(Modifier.fillMaxWidth().height(h))
            }else Row(Modifier.fillMaxWidth().height(h),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Axes(Modifier.weight(1.08f).fillMaxHeight())
                Tools(Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}
@Composable internal fun FanSheet(r:Report,demo:Boolean,link:Link,app:PanelApp,close:()->Unit,run:(Manual)->Unit){
    var selected by remember(r.kind){mutableIntStateOf(0)}
    var draft by remember(selected){mutableStateOf<Int?>(null)}
    fun displayed(index:Int)=if(demo)r.fans[index] else link.shownFan(index)
    val waiting=!demo && selected in link.fanRequests
    val live=displayed(selected)
    val speed=draft?:live?:0
    val action=Manual.Fan(selected+1,speed)
    val until by app.bambu.manualUntil.collectAsState()
    val tick by produceState(now()){while(true){value=now();delay(500)}}
    val reason=when{
        demo->action.blocked(r)
        until>tick->null
        else->link.staleBlock(tick)?:action.blocked(r)
    }
    Sheet("风扇控制",close){
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            listOf("部件冷却","辅助散热","机箱排风").take(r.kind?.fanCount ?: 3).forEachIndexed{i,name->
                val tint=if(i==selected)Blue else Muted
                Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                    .background(if(i==selected)Blue.copy(.17f) else Line)
                    .clickable{selected=i}.padding(vertical=7.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Txt(name,17,tint,true)
                    Txt(displayed(i)?.let{"$it%"}?:"–",22,White,true)
                }
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Key("−10",Modifier.width(62.dp).height(46.dp),enabled=!waiting){draft=(speed-10).coerceAtLeast(0)}
            Slider(enabled=!waiting,value=speed.toFloat(),onValueChange={draft=it.roundToInt()},valueRange=0f..100f,modifier=Modifier.weight(1f))
            Key("+10",Modifier.width(62.dp).height(46.dp),enabled=!waiting){draft=(speed+10).coerceAtMost(100)}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Action("关闭",Icons.Rounded.PowerSettingsNew,Modifier.weight(.75f),White,enabled=!waiting){draft=0}
            Action("满速",Icons.Rounded.Air,Modifier.weight(.75f),Blue,enabled=!waiting){draft=100}
            Action("应用 $speed%",Icons.Rounded.Check,Modifier.weight(1.25f),enabled=!waiting && (demo || tick>=until) && reason==null && draft!=null,filled=true){
                run(action);draft=null
            }
        }
        Box(Modifier.fillMaxWidth().height(26.dp),contentAlignment=Alignment.CenterStart){
            Txt(reason?:if(r.printing)"切片指令可能覆盖手动风速" else "选择风扇并调整转速，点应用生效",
                16,if(reason!=null || r.printing)Amber else Muted)
        }
    }
}
