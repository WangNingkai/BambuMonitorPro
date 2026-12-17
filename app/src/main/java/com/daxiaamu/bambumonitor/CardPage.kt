package com.daxiaamu.bambumonitor

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.io.IOException
import java.util.Locale

private val stampFormat=java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val rounded=RoundedCornerShape(15.dp)
private fun CardItem.displaySize()=when{
    folder->"文件夹"
    size<=0 ->"大小未知"
    size<1048576->"${(size+1023)/1024} KB"
    else->String.format(Locale.US,"%.1f MB",size/1048576.0)
}
private val examples=listOf(CardItem("/cache",true,0),CardItem("/折叠支架.gcode.3mf",false,2183025),
    CardItem("/螺旋花瓶.gcode.3mf",false,12400000),CardItem("/测试方块.gcode",false,181245))
private fun Throwable.cardError()=when(this){
    is DeviceError->detail
    is java.util.zip.ZipException->"切片包已损坏或格式不支持"
    is IOException->"读取失败，请检查存储卡和局域网"
    else->"无法读取切片信息，请检查文件格式"
}
@Composable internal fun CardPage(app:PanelApp,link:Link,r:Report,demo:Boolean,visible:Boolean,started:(PrintPlan)->Unit){
    val config by app.config.collectAsState()
    val printer=config.printer
    val online=demo || link.online
    var dir by remember(printer){mutableStateOf("/")}
    var selected by remember(printer){mutableStateOf<CardItem?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    var files by remember{mutableStateOf(emptyList<CardItem>())}
    var recent by remember{mutableStateOf(true)}
    var query by remember(dir){mutableStateOf("")}
    var searching by remember(dir,visible){mutableStateOf(false)}
    val today=remember(refresh){java.time.LocalDate.now()}
    val rows=remember(files,query,recent,today){cardRows(files,query,recent,today)}
    val scroll=key(dir,query,recent){rememberLazyListState()}
    var plates by remember{mutableStateOf(emptyList<Plate>())}
    var message by remember{mutableStateOf("")}
    var loading by remember{mutableStateOf(false)}
    var sending by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf<PrintPlan?>(null)}
    val scope=rememberCoroutineScope()
    val until by app.bambu.manualUntil.collectAsState()
    val tick by produceState(now(),visible){while(visible){value=now();delay(600)}}
    val reason=when{
        !visible || !online->"打印机未连接"
        demo->r.manualBlock
        until>tick->"请等待上一条指令完成"
        else->link.controlBlock(tick)
    }
    fun up(){
        if(sending)return
        if(selected!=null)selected=null else dir=dir.substringBeforeLast('/').ifEmpty{"/"}
    }
    BackHandler(sending || selected!=null || dir!="/"){up()}
    LaunchedEffect(printer,dir,refresh,selected,online,visible){
        confirm=null
        message="";loading=false;plates=emptyList()
        if(!visible || !online){files=emptyList();message="请先连接 P1S";return@LaunchedEffect}
        loading=true
        val item=selected
        try{
            if(item==null){
                files=emptyList()
                files=if(demo)if(dir=="/") examples else examples.drop(1).map{it.copy(path="/cache/"+it.name)}
                    else app.bambu.card().list(dir)
            }else{
                if(demo)plates=if(item.raw)listOf(Plate(0)) else listOf(1,2).map{idx->
                    Plate(idx,listOf(Material(1,"PLA","61E4B0")),1,"Bambu Lab P1S","0.4",3100*idx)
                }else{
                    var previous=-1L
                    plates=app.bambu.card().inspect(item,app.cacheDir){bytes->
                        val percent=bytes*100/item.size
                        if(percent!=previous){previous=percent;message="读取切片  $percent%"}
                    }
                }
                message=""
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){message=e.cardError()}
        finally{loading=false}
    }
    val item=selected
    Column(Modifier.fillMaxSize().padding(horizontal=11.dp).padding(bottom=9.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(Modifier.fillMaxWidth().height(46.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            if(item!=null || dir!="/")IconButton(onClick={up()},enabled=!sending){Glyph(Icons.Rounded.ArrowBack,Mint,26,"返回目录")}
            else Glyph(Icons.Rounded.SdCard,Mint,26)
            Txt(item?.name ?: if(dir=="/")"存储卡" else "存储卡$dir",20,White,true,Modifier.weight(1f))
            if(item==null && !loading && message.isBlank()){
                Txt("${rows.count{!it.folder}} 个文件",16,Muted)
                TextButton(onClick={recent=!recent}){
                    Glyph(Icons.Rounded.Sort,Blue,21)
                    Txt(if(recent)"最新" else "名称",17,Blue,true)
                }
                TextButton(onClick={searching=true}){
                    Glyph(Icons.Rounded.Search,Mint,21)
                    Txt("搜索",17,Mint,true)
                }
            }
            if(!sending && !loading)TextButton(onClick={refresh++}){Glyph(Icons.Rounded.Refresh,Blue,22);Txt("刷新",17,Blue,true)}
        }
        if(loading || message.isNotBlank() || item==null && files.isEmpty()){
            Column(Modifier.weight(1f).fillMaxWidth().clip(rounded).background(SurfaceColor).padding(16.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp,Alignment.CenterVertically)){
                if(loading)LinearProgressIndicator(Modifier.width(230.dp))
                else Glyph(Icons.Rounded.FolderOpen,Muted,36)
                Txt(message.ifBlank{if(loading)if(item==null)"正在读取目录…" else "正在读取切片…" else "此目录中没有可打印文件"},
                    19,if(loading)White else Muted,true,lines=3)
                if(!loading && item!=null)TextButton(onClick={up()}){Txt("返回文件列表",18,Mint)}
            }
        }else if(item==null){
            if(query.isNotBlank()){
                Row(Modifier.fillMaxWidth().clip(rounded).background(SurfaceColor).clickable{query=""}.padding(10.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Txt(if(rows.isEmpty())"没有匹配文件 · $query" else "正在筛选 · $query",17,Mint,true,Modifier.weight(1f))
                    Txt("清除",17,Blue,true)
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f),state=scroll,verticalArrangement=Arrangement.spacedBy(6.dp)){
                items(rows,key={it.path}){f->
                    Row(Modifier.fillMaxWidth().clip(rounded).background(SurfaceColor)
                        .clickable{if(f.folder)dir=f.path else selected=f}.padding(horizontal=15.dp,vertical=12.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        Glyph(if(f.folder)Icons.Rounded.Folder else Icons.Rounded.ViewInAr,
                            if(f.folder)Amber else Mint,28)
                        Column(Modifier.weight(1f)){
                            Txt(if(f.path=="/cache")"缓存 / cache" else f.name,19,White,true,lines=2)
                            if(f.stamp.isNotBlank())Txt(remember(f,today){
                                f.fileDate(today)?.format(stampFormat)?.let{if(':' in f.stamp || f.stamp.length>=14)it else it.take(10)}?:f.stamp
                            },15,Muted)
                        }
                        Txt(f.displaySize(),17,Muted,true)
                        Glyph(Icons.Rounded.ChevronRight,Muted,25)
                    }
                }
            }
        }else if(plates.isNotEmpty()){
            key(item,plates){
                PlateView(item,plates,r,reason,sending){confirm=it}
            }
        }
    }
    if(searching){
        var text by remember{mutableStateOf(query)}
        Sheet("搜索当前目录",{searching=false}){
            Field("文件名或关键词",text){text=it}
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Action("清除",Icons.Rounded.Clear,Modifier.weight(1f),White){query="";searching=false}
                Action("搜索",Icons.Rounded.Search,Modifier.weight(1f),filled=true){query=text.trim();searching=false}
            }
        }
    }
    LaunchedEffect(r.state,r.busyAms){confirm=null}
    confirm?.let{plan->
        val warning=reason?:plan.blocked(r)
        Sheet(if(demo)"演示打印" else "确认在 P1S 上打印？",{if(!sending)confirm=null}){
            Txt(plan.item.path,18,White,true,lines=4)
            Txt(if(plan.item.raw)"原始 G-code · 按文件中的指令运行" else
                "第 ${plan.plate.number} 盘 · "+(if(plan.ams)plan.plate.materials.joinToString("  "){"${it.index} → ${slotName(plan.mapping[it.index]?.number?:255)}"} else "外置料架")+
                (if(plan.level)" · 自动调平" else " · 不调平")+(if(plan.timelapse)" · 延时摄影" else ""),17,Mint,true,lines=12)
            Txt(warning?:"请确认切片匹配 P1S、喷嘴、打印板和耗材。移除旧成品并清空运动范围，启动后会加热并移动。",17,Amber,lines=4)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Action("取消",Icons.Rounded.Close,Modifier.weight(1f),White,enabled=!sending){confirm=null}
                Action(if(sending)"正在核对…" else "确认开打",Icons.Rounded.Print,Modifier.weight(1f),enabled=!sending && warning==null,filled=true){
                    if(sending || confirm!==plan)return@Action
                    sending=true
                    scope.launch{
                        try{
                            if(!demo)app.bambu.startPrint(plan,printer)
                            confirm=null
                            if(!demo)app.notice("打印请求已发送，请以打印机上报为准")
                            started(plan)
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){confirm=null;app.notice(if(e is DeviceError)e.detail else "发送异常，请核对打印机状态，勿重复开打")}
                        finally{sending=false}
                    }
                }
            }
        }
    }
}
@Composable private fun PlateView(item:CardItem,plates:List<Plate>,r:Report,reason:String?,sending:Boolean,confirm:(PrintPlan)->Unit){
    var page by remember{mutableIntStateOf(0)}
    val plate=plates[page]
    val preview=remember(plate){
        plate.thumb?.let{data->
            val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(data,0,data.size,options)
            if(options.outWidth in 1..2048 && options.outHeight in 1..2048)
                BitmapFactory.decodeByteArray(data,0,data.size)?.asImageBitmap() else null
        }
    }
    var ams by remember(plate){mutableStateOf(plate.materials.isNotEmpty() && (plate.materials.size>1 || r.slots.isNotEmpty()))}
    var mapping by remember(plate){mutableStateOf<Map<Int,Spool>>(emptyMap())}
    var picking by remember(plate){mutableStateOf<Material?>(null)}
    var level by remember{mutableStateOf(true)}
    var lapse by remember{mutableStateOf(false)}
    val plan=PrintPlan(item,plate,ams,mapping,level,lapse)
    val warning=reason ?: plan.blocked(r)
    Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Column(Modifier.weight(.85f).fillMaxHeight().clip(rounded).background(SurfaceColor).padding(10.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)){
            if(plates.size>1)Row(Modifier.fillMaxWidth().height(42.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick={page--},enabled=page>0){Glyph(Icons.Rounded.ChevronLeft,if(page>0)Mint else Muted,28,"上一盘")}
                Box(Modifier.weight(1f),contentAlignment=Alignment.Center){Txt("第 ${plate.number} 盘",19,White,true)}
                IconButton(onClick={page++},enabled=page<plates.lastIndex){Glyph(Icons.Rounded.ChevronRight,if(page<plates.lastIndex)Mint else Muted,28,"下一盘")}
            }
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                if(preview!=null)Image(preview,"打印盘预览",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                else Glyph(Icons.Rounded.ViewInAr,Blue,65)
            }
            Txt(if(item.raw)"G-code" else plate.model.ifBlank{"请核对切片机型"},17,White,true)
            Txt(listOfNotNull(item.displaySize(),if(plate.seconds>0)"约 ${(plate.seconds+59)/60} 分" else null,
                if(plate.nozzle.isNotBlank())plate.nozzle+" mm" else null).joinToString(" · "),16,Muted)
        }
        Column(Modifier.weight(1.15f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Column(Modifier.weight(1f).fillMaxWidth().clip(rounded).background(SurfaceColor)
                .verticalScroll(rememberScrollState()).padding(horizontal=14.dp,vertical=4.dp)){
                if(item.raw)Txt("原始 G-code 使用文件中的温度、运动和进料指令。请确认文件可信且为本机切片。",17,Amber,lines=6)
                else{
                    if(plate.materials.isNotEmpty())SwitchRow("使用 AMS",ams){ams=it}
                    if(ams)plate.materials.forEach{material->
                        val slot=mapping[material.index]
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{picking=material},
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            val color=runCatching{Color(android.graphics.Color.parseColor("#"+material.color))}.getOrDefault(Muted)
                            Glyph(Icons.Rounded.Album,color,23)
                            Txt("${material.index}  ${material.type}",17,White,true,Modifier.weight(1f))
                            Txt(if(slot==null)"选择料槽  ›" else slotName(slot.number)+"  ›",17,Mint,true)
                        }
                    }else Hint(if(plate.materials.isEmpty())"未读到耗材配置，只可用外置料架" else "将使用外置料架")
                    SwitchRow("自动调平",level){level=it}
                    SwitchRow("延时摄影",lapse){lapse=it}
                }
            }
            if(warning!=null)Txt(warning,16,Amber,true,lines=2)
            Action("开始打印",Icons.Rounded.Print,Modifier.fillMaxWidth(),filled=true,enabled=warning==null && !sending){confirm(plan)}
        }
    }
    picking?.let { m->
        Sheet("耗材 ${m.index} · ${m.type} 选择料槽",{picking=null}){
            val available=r.slots.filter{r.present(it.number)}
            if(available.isEmpty())Hint("没有识别到可用料槽")
            available.forEach { s->
                val same=m.type.isBlank() || s.type.equals(m.type,true)
                Row(Modifier.fillMaxWidth().clip(rounded).background(Line)
                    .clickable(enabled=same){mapping=mapping+(m.index to s);picking=null}.padding(12.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    val color=runCatching{Color(android.graphics.Color.parseColor("#"+s.color))}.getOrDefault(Muted)
                    Glyph(Icons.Rounded.Album,color,28)
                    Txt("${slotName(s.number)}   ${s.type}",19,White,true,Modifier.weight(1f))
                    Txt(if(same)"选用  ›" else "材料不符",17,if(same)Mint else Muted,true)
                }
            }
        }
    }
}
