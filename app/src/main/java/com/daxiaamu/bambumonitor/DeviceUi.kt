package com.daxiaamu.bambumonitor

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*

internal fun icon(d:Device)=when {
    d.rule==Rule.AMS || "fan" in d.model || "扇" in d.name -> Icons.Rounded.Air
    d.rule==Rule.FACE || "light" in d.model || "灯" in d.name -> Icons.Rounded.Lightbulb
    else -> Icons.Rounded.PowerSettingsNew
}
@Composable fun Sheet(title:String,close:()->Unit,content:@Composable ColumnScope.()->Unit){
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Column(Modifier.imePadding().padding(14.dp).widthIn(max=520.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(SurfaceColor).padding(18.dp).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(11.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Txt(title,19,White,true,Modifier.weight(1f))
                IconButton(onClick=close){Glyph(Icons.Rounded.Close,Muted,22,"关闭")}
            }
            content()
        }
    }
}

@Composable private fun DeviceLine(text:String,size:Int=16,color:Color=Muted,bold:Boolean=false,mod:Modifier=Modifier){
    key(text){
        val scroll=rememberScrollState()
        Txt(text,size,color,bold,mod.drawWithContent {
            drawContent()
            // Check after measurement so short descriptions never get a faded end.
            if(scroll.canScrollForward && scroll.maxValue!=Int.MAX_VALUE){
                drawRect(Brush.horizontalGradient(listOf(Color.Transparent,SurfaceColor),
                    startX=(this.size.width-24.dp.toPx()).coerceAtLeast(0f),endX=this.size.width))
            }
        }.horizontalScroll(scroll))
    }
}

@Composable private fun DeviceTile(d:Device,state:Reading,detect:Boolean,link:Link,
                                   edit:()->Unit,sync:(Boolean?)->Unit){
    val on=state.displayed
    val active=on==true && !state.unconfirmed
    val accent=if(active)Mint else Muted
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(SurfaceColor)
        .padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(12.dp)){
            Box(Modifier.size(44.dp).background(if(active)Mint.copy(.14f) else Line,CircleShape),
                contentAlignment=Alignment.Center){Glyph(icon(d),accent,27)}
            DeviceLine(d.name,22,White,true,Modifier.weight(1f))
            if(on!=null && !state.unconfirmed)Switch(on,{sync(it)},enabled=state.canToggle,
                colors=SwitchDefaults.colors(disabledCheckedTrackColor=Mint.copy(.65f),disabledCheckedThumbColor=BG))
            else IconButton(onClick={sync(null)},enabled=!state.busy){Glyph(Icons.Rounded.Refresh,desc="刷新设备状态")}
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)){
            DeviceLine(d.route.label+" · "+d.rule.label,17,mod=Modifier.weight(1f))
            IconButton(onClick=edit){Glyph(Icons.Rounded.Tune,Muted,24,"配置联动")}
        }
        if(state.note.isNotBlank())DeviceLine(state.note,color=Amber)
        if(d.rule==Rule.FACE && !detect)DeviceLine("前摄未启用，请在面板设置中打开人在检测。")
        if(d.rule==Rule.AMS){
            DeviceLine("开启耗材  ${d.types.joinToString("、")}   ·   结束延时 ${d.delayMin} 分钟")
            if(!link.online || link.report.printing && link.report.current==null)
                DeviceLine("等待 AMS 数据，保持现状",color=Amber)
        }
    }
}

@Composable fun DevicesPage(app:PanelApp,adding:Boolean,setAdding:(Boolean)->Unit){
    val cfg by app.config.collectAsState()
    val readings by app.readings.collectAsState()
    val link by app.bambu.status.collectAsState()
    var edit by remember { mutableStateOf<Device?>(null) }
    var route by remember { mutableStateOf<Route?>(null) }
    var remove by remember { mutableStateOf<Route?>(null) }
    if(cfg.devices.isEmpty()){
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(14.dp)){
                Glyph(Icons.Rounded.Devices,Muted,48)
                Txt("还没有绑定设备",21,White,true)
                Action("添加设备",Icons.Rounded.Add,Modifier.width(200.dp),filled=true){setAdding(true)}
            }
        }
    }else{
        LazyVerticalGrid(columns=GridCells.Adaptive(295.dp),modifier=Modifier.fillMaxSize(),
            contentPadding=PaddingValues(start=12.dp,end=12.dp,bottom=12.dp,top=4.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            items(cfg.devices,key={it.key}){d->
                DeviceTile(d,readings[d.key]?:Reading(),cfg.detect,link,{edit=d}){app.sync(d,it)}
            }
        }
    }
    if(adding && route==null && remove==null && edit==null)Sheet("添加设备",{setAdding(false)}){
        Action(if(cfg.mi.isEmpty())"扫码连接米家" else "从米家账号选择",Icons.Rounded.QrCode2,Modifier.fillMaxWidth(),filled=true){route=Route.MI}
        Hint("米家中国大陆账号，使用另一台手机扫码。设备列表与控制通过小米云端完成，需要联网。")
        Action("局域网直连",Icons.Rounded.Wifi,Modifier.fillMaxWidth()){setAdding(false);edit=Device()}
        Hint("支持本地 MIoT 开关的设备需要 IP 和 Token。")
        Action("Home Assistant",Icons.Rounded.Home,Modifier.fillMaxWidth(),Blue){route=Route.HA}
        Hint("选择现有的灯、风扇、开关或辅助开关。已有 HA 自动化时请选择手动，避免重复控制。")
        if(cfg.mi.isNotBlank())TextButton(onClick={remove=Route.MI}){Txt("退出米家账号",14,Red)}
        if(cfg.haUrl.isNotBlank())TextButton(onClick={remove=Route.HA}){Txt("断开 Home Assistant",14,Red)}
    }
    remove?.let { rt->
        AlertDialog(onDismissRequest={remove=null},title={Txt("断开 ${rt.label}？",18,White,true)},
            text={Hint("将从本机移除该连接的凭据、设备与联动。不会向设备发送开关指令。")},
            confirmButton={TextButton(onClick={
                val c=cfg.copy(devices=cfg.devices.filter{it.route!=rt})
                app.save(if(rt==Route.HA)c.copy(haUrl="",haToken="") else c.copy(mi=""));remove=null
            }){Txt("断开",14,Red)}},dismissButton={TextButton(onClick={remove=null}){Txt("取消")}})
    }
    route?.let { rt->Picker(app,rt,{route=null}){route=null;setAdding(false);edit=it} }
    edit?.let { d-> Editor(app,d){edit=null} }
}

@Composable fun Picker(app:PanelApp,route:Route,close:()->Unit,select:(Device)->Unit){
    val cfg by app.config.collectAsState()
    var url by remember {mutableStateOf(cfg.haUrl)}
    var token by remember {mutableStateOf(cfg.haToken)}
    var code by remember {mutableStateOf<ImageBitmap?>(null)}
    var list by remember {mutableStateOf(emptyList<Device>())}
    var progress by remember {mutableStateOf("")}
    var search by remember {mutableStateOf("")}
    var run by remember {mutableIntStateOf(if(route==Route.MI || token.isNotEmpty()) 1 else 0)}
    var busy by remember {mutableStateOf(false)}
    val mi=route==Route.MI
    val login=remember(run){ MiLogin() }
    DisposableEffect(login){onDispose { login.cancel() }}
    LaunchedEffect(run){
        if(run==0)return@LaunchedEffect
        busy=true
        try {
            if(mi){
                var session=cfg.mi
                if(session.isEmpty()){
                    progress="正在请求小米登录二维码…"
                    val bytes=withContext(Dispatchers.IO){ login.qr() }
                    code=BitmapFactory.decodeByteArray(bytes,0,bytes.size).asImageBitmap()
                    progress="请用另一台手机的米家 App 扫码并确认"
                    session=withContext(Dispatchers.IO){ login.finish() }
                    if(!app.save(app.config.value.copy(mi=session)))return@LaunchedEffect
                    code=null
                }
                progress="正在获取米家设备…"
                list=withContext(Dispatchers.IO){ Xiaomi(session).devices() }
            }else{
                progress="正在读取 HA 实体…"
                val c=cfg.copy(haUrl=url,haToken=token)
                list=withContext(Dispatchers.IO){ Home.devices(c) }
                if(!app.save(app.config.value.copy(haUrl=url,haToken=token)))list=emptyList()
            }
            progress=if(list.isEmpty())"没有找到可用设备" else "选择需要添加的设备"
        } catch(e:CancellationException){throw e}
        catch(e:Exception){progress=e.explain();code=null}
        finally {busy=false}
    }
    Sheet(route.label,close){
        if(!mi && cfg.haUrl.isBlank()){
            Field("服务器地址，含 http(s) 和端口",url){if(!busy)url=it.trim()}
            Field("长期访问令牌",token,true){if(!busy)token=it.trim()}
            Hint("推荐 HTTPS。仅允许在可信私网 IP 使用明文 HTTP，如 http://192.168.1.10:8123。HTTP 会明文发送令牌。")
        }
        code?.let { Image(it,"小米登录二维码",Modifier.size(240.dp).align(Alignment.CenterHorizontally).background(Color.White).padding(8.dp)) }
        if(progress.isNotBlank())Txt(progress,14,if(busy || list.isNotEmpty())Mint else Amber,lines=3)
        if(busy && code==null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(!busy && list.isEmpty()) Action(if(run==0)"连接并读取" else "重试",Icons.Rounded.Refresh,Modifier.fillMaxWidth(),enabled=mi || Home.valid(url) && token.isNotEmpty()){run++}
        if(list.isNotEmpty()){
            Field("搜索设备名称或型号",search){search=it}
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=230.dp)){
                items(list.filter { it.name.contains(search,true) || it.model.contains(search,true) }){d->
                    Column(Modifier.fillMaxWidth().clickable{select(d)}.padding(vertical=13.dp)){
                        Txt(d.name,16,White,true);Txt(d.model,12,Muted)
                    }
                    HorizontalDivider(color=Line)
                }
            }
        }
    }
}

@Composable fun Editor(app:PanelApp,original:Device,close:()->Unit){
    val cfg by app.config.collectAsState()
    val current by app.bambu.status.collectAsState()
    val existing=cfg.devices.any { it.key==original.key }
    var d by remember {mutableStateOf(original)}
    var si by remember {mutableStateOf(d.si.toString())}
    var pi by remember {mutableStateOf(d.pi.toString())}
    var delay by remember {mutableStateOf(d.delayMin.toString())}
    var note by remember {mutableStateOf("")}
    var checking by remember {mutableStateOf(false)}
    var verified by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    val dev=d.copy(si=si.toIntOrNull()?:0,pi=pi.toIntOrNull()?:0,delayMin=delay.toIntOrNull()?:0)
    val valid=(d.route!=Route.LAN || privateIp(d.id) && d.token.matches(Regex("[0-9A-Fa-f]{32}"))) && dev.si>0 && dev.pi>0
    val duplicate=cfg.devices.any { it.key!=dev.key && it.identity==dev.identity }
    val signature=dev.identity+d.token
    val ruleOk=d.rule!=Rule.AMS || dev.types.isNotEmpty() && (delay.toIntOrNull()?:-1) in 0..180
    Sheet(if(existing)"编辑设备与联动" else "绑定设备",close){
        if(d.model.isNotBlank())Hint(d.model)
        Field("设备名称",d.name){d=d.copy(name=it)}
        if(d.route==Route.LAN){
            Field("设备 IP",d.id){d=d.copy(id=it.trim())}
            Field("32 位十六进制 Token",d.token,true){d=d.copy(token=it.trim())}
        }
        if(d.route!=Route.HA){
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Field("SIID",si,numeric=true,mod=Modifier.weight(1f)){si=it}
                Field("PIID",pi,numeric=true,mod=Modifier.weight(1f)){pi=it}
            }
            Hint("填写主开关的 MIoT 服务和属性编号。常见值为 2 / 1，型号不同可能有差异。请确认对应的是电源开关。")
        }
        Action(if(checking)"正在读取" else "测试读取开关",Icons.Rounded.Refresh,Modifier.fillMaxWidth(),enabled=valid && !checking){
            checking=true
            scope.launch {
                try {
                    val on=withContext(Dispatchers.IO){operate(cfg,dev)}
                    verified=signature;note=if(on)"当前已开启" else "当前已关闭"
                }catch(e:Exception){note=e.explain();verified=""}
                finally {checking=false}
            }
        }
        if(note.isNotBlank())Txt(note,14,if(verified==signature)Mint else Amber,lines=3)
        Txt("控制方式",16,White,true)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Rule.entries.forEach{ rule->
                FilterChip(selected=rule==d.rule,onClick={d=d.copy(rule=rule)},label={Text(rule.label,fontSize=12.sp)})
            }
        }
        when(d.rule){
            Rule.MANUAL -> Hint("仅手动控制。已有 HA 联动时建议保留此项。")
            Rule.FACE -> Hint("检测到人脸时开，连续 30 秒未检测到人脸时关。需要在设置中启用前摄。")
            Rule.AMS -> {
                Field("开启耗材，如 ABS, ASA",d.materials){d=d.copy(materials=it)}
                val types=current.report.slots.map{it.type}.filter{it.isNotBlank()}.distinct()
                if(types.isNotEmpty())Row(Modifier.horizontalScroll(rememberScrollState())){
                    types.forEach { type ->
                        FilterChip(selected=type.uppercase() in d.types,onClick={
                            val t=type.uppercase()
                            d=d.copy(materials=(if(t in d.types)d.types-t else d.types+t).joinToString(", "))
                        },label={Text(type)})
                    }
                }
                Field("结束后延时关闭（0–180 分钟）",delay,numeric=true){delay=it}
                Hint("按 AMS 当前材料完整名称匹配，多个用逗号分隔。打印或暂停时匹配则开，其他已知材料关。换料未知或掉线时保持，结束后按延时关闭。")
            }
        }
        if(d.rule!=Rule.MANUAL) Hint("保存后按当前条件执行。手动操作保持到下一次条件变化。")
        if(duplicate)Txt("此开关已添加",14,Amber)
        val same=existing && dev.identity==original.identity && d.token==original.token
        Action(if(existing)"保存" else "添加到工作台",Icons.Rounded.Check,Modifier.fillMaxWidth(),
            enabled=valid && !duplicate && d.name.isNotBlank() && ruleOk && !checking && (same || verified==signature),filled=true){
            val updated=if(existing)cfg.devices.map{if(it.key==d.key)dev else it} else cfg.devices+dev
            if(app.save(cfg.copy(devices=updated)))close()
        }
        if(existing) TextButton(onClick={if(app.save(cfg.copy(devices=cfg.devices.filter{it.key!=d.key})))close()}){Txt("从工作台移除",14,Red)}
    }
}
